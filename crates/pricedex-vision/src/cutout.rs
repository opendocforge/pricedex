//! Détourage des photos de produits scellés : le fond blanc s'en va, il reste la boîte.
//!
//! Fait ici pour qu'Android et l'iPhone montrent exactement la même image. Tout est géométrique :
//! pas de modèle à embarquer, et le résultat est le même à chaque fois.

/// Produit détouré : pixels RGBA (couleurs non multipliées par l'opacité), au plus près du bord.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct CutOut {
    pub rgba: Vec<u8>,
    pub width: usize,
    pub height: usize,
}

/// Blanc du fond, puis presque blanc du flou de compression autour du produit.
const WHITE: u8 = 252;
const NEAR_WHITE: u8 = 236;
const FRINGE: u8 = 205;
/// Part du contour de la photo qui doit être blanche pour parler de fond blanc.
const MIN_WHITE_BORDER: f32 = 0.05;
/// En dessous de cette part du plus grand morceau, un morceau est une poussière.
const DUST: f32 = 0.02;
/// Au-delà de cette part de blanc sur son pourtour, la boîte est blanche : le fond a pu y entrer.
const MIN_WHITE_EDGE: f32 = 0.2;

/// Retire le fond blanc d'une photo de produit (pixels RGBA, `width` par ligne). `None` quand la photo n'a
/// pas de fond blanc : elle se montre alors entière.
///
/// Les photos de caisses montrent une boîte et, à côté, une pastille noire « x10 » : la pastille est
/// reposée sur le coin de la boîte.
pub fn cut_out_product(rgba: &[u8], width: usize) -> Option<CutOut> {
    let height = (rgba.len() / 4).checked_div(width)?;
    if width < 16 || height < 16 {
        return None;
    }
    // Réglé sur des photos de 1 000 points ; les distances suivent la taille.
    let scale = width.max(height) as f32 / 1000.0;
    let px = |v: f32| ((v * scale).round() as usize).max(1);
    // Une marge blanche fait communiquer tout le tour de la photo.
    let pad = px(14.0) + 2;
    let (w, h) = (width + 2 * pad, height + 2 * pad);
    let mut low = vec![255u8; w * h];
    let mut spread = vec![0u8; w * h];
    for y in 0..height {
        for x in 0..width {
            let p = &rgba[(y * width + x) * 4..][..4];
            // Déjà transparent : du fond.
            if p[3] >= 128 {
                let (min, max) = (p[0].min(p[1]).min(p[2]), p[0].max(p[1]).max(p[2]));
                low[(y + pad) * w + x + pad] = min;
                spread[(y + pad) * w + x + pad] = max - min;
            }
        }
    }
    let border = (0..width).flat_map(|x| [(x, 0), (x, height - 1)]).chain((0..height).flat_map(|y| [(0, y), (width - 1, y)]));
    let white_border = border.filter(|&(x, y)| low[(y + pad) * w + x + pad] >= WHITE).count();
    if (white_border as f32) < MIN_WHITE_BORDER * (2 * (width + height)) as f32 {
        return None;
    }

    let mut background = flood_background(&low, w, h, px(9.0));
    // Retour au bord du produit : à travers le blanc, puis le presque blanc que laisse la compression.
    grow(&mut background, w, px(9.0) + 2, |i| low[i] >= 248);
    grow(&mut background, w, px(8.0), |i| low[i] >= NEAR_WHITE && spread[i] <= 14);
    grow(&mut background, w, px(3.0), |i| low[i] >= FRINGE);

    let mut product: Vec<bool> = background.iter().map(|b| !b).collect();
    // Referme les entailles étroites (un bord blanc mangé), puis gomme les éclats qui dépassent.
    product = erode(&dilate(&product, w, h, px(9.0)), w, h, px(9.0));
    product = dilate(&erode(&product, w, h, px(5.0)), w, h, px(5.0));
    if white_edge(&product, &low, w, h, px(12.0)) > MIN_WHITE_EDGE {
        close_notches(&mut product, w, h, px(130.0));
    }
    fill_holes(&mut product, w, h);

    let (labels, pieces) = components(&product, w, h);
    let largest = pieces.iter().map(|p| p.area).max()?;
    let mut badge = None;
    let mut kept = vec![false; pieces.len()];
    for (i, piece) in pieces.iter().enumerate() {
        if (piece.area as f32) < DUST * largest as f32 {
            continue;
        }
        if badge.is_none() && piece.area * 5 < largest * 3 && is_badge(piece, i, &labels, &low, &spread, w) {
            badge = Some(i);
        } else {
            kept[i] = true;
        }
    }
    let source = Source { rgba, width, height, pad, w, h };
    let body = source.cut(&labels.iter().map(|l| l.is_some_and(|l| kept[l])).collect::<Vec<_>>(), px(2.0))?;
    let Some(badge) = badge else { return Some(body) };
    let badge = source.cut(&labels.iter().map(|l| *l == Some(badge)).collect::<Vec<_>>(), px(2.0))?;
    Some(with_badge(&body, &badge))
}

/// Fond blanc relié au tour de la photo, sans passer par une ouverture plus étroite que `2 × reach` : le
/// blanc imprimé sur la boîte touche souvent celui du fond.
fn flood_background(low: &[u8], w: usize, h: usize, reach: usize) -> Vec<bool> {
    let white: Vec<bool> = low.iter().map(|v| *v >= WHITE).collect();
    // Le hors-cadre compte comme blanc : seul un point du produit resserre l'ouverture.
    let open: Vec<bool> = dilate(&white.iter().map(|v| !v).collect::<Vec<_>>(), w, h, reach).iter().map(|v| !v).collect();
    let mut seen = vec![false; w * h];
    let mut queue = vec![0usize];
    seen[0] = true;
    while let Some(i) = queue.pop() {
        for n in neighbours(i, w, h) {
            if open[n] && !seen[n] {
                seen[n] = true;
                queue.push(n);
            }
        }
    }
    seen
}

fn neighbours(i: usize, w: usize, h: usize) -> impl Iterator<Item = usize> {
    let (x, y) = (i % w, i / w);
    [(x > 0).then(|| i - 1), (x + 1 < w).then(|| i + 1), (y > 0).then(|| i - w), (y + 1 < h).then(|| i + w)].into_iter().flatten()
}

/// Étend `mask` de `steps` points, seulement là où `allowed` le permet.
fn grow(mask: &mut [bool], w: usize, steps: usize, allowed: impl Fn(usize) -> bool) {
    let h = mask.len() / w;
    let mut edge: Vec<usize> = (0..mask.len()).filter(|&i| mask[i] && neighbours(i, w, h).any(|n| !mask[n])).collect();
    for _ in 0..steps {
        let mut next = Vec::new();
        for &i in &edge {
            for n in neighbours(i, w, h) {
                if !mask[n] && allowed(n) {
                    mask[n] = true;
                    next.push(n);
                }
            }
        }
        edge = next;
    }
}

/// Nombre de points de `mask` dans un carré de `2 × r + 1` autour de chaque point (hors cadre : aucun).
fn counts(mask: &[bool], w: usize, h: usize, r: usize) -> Vec<u32> {
    let mut rows = vec![0u32; w * h];
    for y in 0..h {
        let line = &mask[y * w..(y + 1) * w];
        let mut sum: u32 = line[..r.min(w)].iter().map(|b| u32::from(*b)).sum();
        for x in 0..w {
            if x + r < w {
                sum += u32::from(line[x + r]);
            }
            if x > r {
                sum -= u32::from(line[x - r - 1]);
            }
            rows[y * w + x] = sum;
        }
    }
    let mut out = vec![0u32; w * h];
    let mut sums = vec![0u32; w];
    for y in 0..r.min(h) {
        for x in 0..w {
            sums[x] += rows[y * w + x];
        }
    }
    for y in 0..h {
        for x in 0..w {
            if y + r < h {
                sums[x] += rows[(y + r) * w + x];
            }
            if y > r {
                sums[x] -= rows[(y - r - 1) * w + x];
            }
            out[y * w + x] = sums[x];
        }
    }
    out
}

fn dilate(mask: &[bool], w: usize, h: usize, r: usize) -> Vec<bool> {
    counts(mask, w, h, r).into_iter().map(|c| c > 0).collect()
}

fn erode(mask: &[bool], w: usize, h: usize, r: usize) -> Vec<bool> {
    let full = ((2 * r + 1) * (2 * r + 1)) as u32;
    counts(mask, w, h, r).into_iter().map(|c| c == full).collect()
}

/// Part de blanc sur le pourtour du produit, épais de `depth` points.
fn white_edge(product: &[bool], low: &[u8], w: usize, h: usize, depth: usize) -> f32 {
    let inside = erode(product, w, h, depth);
    let (mut edge, mut white) = (0usize, 0usize);
    for i in (0..w * h).filter(|&i| product[i] && !inside[i]) {
        edge += 1;
        white += usize::from(low[i] >= NEAR_WHITE);
    }
    white as f32 / edge.max(1) as f32
}

/// Comble les entailles : du vide pris entre deux bords d'un même morceau, distants d'au plus `reach` points.
fn close_notches(product: &mut [bool], w: usize, h: usize, reach: usize) {
    let (labels, _) = components(product, w, h);
    let mut close = |line: &mut dyn Iterator<Item = usize>| {
        // Dernier point du produit rencontré sur la ligne : son morceau, et le vide parcouru depuis.
        let mut last: Option<(usize, Vec<usize>)> = None;
        for i in line {
            match (labels[i], &mut last) {
                (Some(piece), _) => {
                    let gap = last.replace((piece, Vec::new()));
                    if let Some((_, gap)) = gap.filter(|(before, gap)| *before == piece && gap.len() <= reach) {
                        gap.into_iter().for_each(|p| product[p] = true);
                    }
                }
                (None, Some((_, gap))) => gap.push(i),
                (None, None) => {}
            }
        }
    };
    (0..w).for_each(|x| close(&mut (0..h).map(|y| y * w + x)));
    (0..h).for_each(|y| close(&mut (0..w).map(|x| y * w + x)));
}

/// Tout ce que le tour de la photo n'atteint pas appartient au produit.
fn fill_holes(product: &mut [bool], w: usize, h: usize) {
    let mut outside = vec![false; w * h];
    let mut queue = vec![0usize];
    outside[0] = true;
    while let Some(i) = queue.pop() {
        for n in neighbours(i, w, h) {
            if !product[n] && !outside[n] {
                outside[n] = true;
                queue.push(n);
            }
        }
    }
    for (p, o) in product.iter_mut().zip(outside) {
        *p = !o;
    }
}

#[derive(Debug, Clone, Copy)]
struct Piece {
    area: usize,
    left: usize,
    top: usize,
    right: usize,
    bottom: usize,
}

fn components(mask: &[bool], w: usize, h: usize) -> (Vec<Option<usize>>, Vec<Piece>) {
    let mut labels = vec![None; w * h];
    let mut pieces = Vec::new();
    let mut queue = Vec::new();
    for start in 0..w * h {
        if !mask[start] || labels[start].is_some() {
            continue;
        }
        let id = pieces.len();
        let mut piece = Piece { area: 0, left: w, top: h, right: 0, bottom: 0 };
        labels[start] = Some(id);
        queue.push(start);
        while let Some(i) = queue.pop() {
            let (x, y) = (i % w, i / w);
            piece.area += 1;
            piece.left = piece.left.min(x);
            piece.right = piece.right.max(x);
            piece.top = piece.top.min(y);
            piece.bottom = piece.bottom.max(y);
            for n in neighbours(i, w, h) {
                if mask[n] && labels[n].is_none() {
                    labels[n] = Some(id);
                    queue.push(n);
                }
            }
        }
        pieces.push(piece);
    }
    (labels, pieces)
}

/// Pastille « x10 » : un disque, noir pour l'essentiel et sans couleur.
fn is_badge(piece: &Piece, id: usize, labels: &[Option<usize>], low: &[u8], spread: &[u8], w: usize) -> bool {
    let (pw, ph) = ((piece.right - piece.left + 1) as f32, (piece.bottom - piece.top + 1) as f32);
    let fill = piece.area as f32 / (pw * ph);
    if !(0.9..1.12).contains(&(pw / ph)) || !(0.73..0.84).contains(&fill) {
        return false;
    }
    let (mut dark, mut coloured) = (0usize, 0usize);
    for y in piece.top..=piece.bottom {
        for i in y * w + piece.left..=y * w + piece.right {
            if labels[i] == Some(id) {
                dark += usize::from(low[i] < 40);
                coloured += usize::from(spread[i] > 60);
            }
        }
    }
    dark * 2 > piece.area && coloured * 20 < piece.area
}

struct Source<'a> {
    rgba: &'a [u8],
    width: usize,
    height: usize,
    pad: usize,
    w: usize,
    h: usize,
}

impl Source<'_> {
    fn colour(&self, x: usize, y: usize) -> [u8; 3] {
        if x < self.pad || y < self.pad || x >= self.pad + self.width || y >= self.pad + self.height {
            return [255; 3];
        }
        let i = ((y - self.pad) * self.width + x - self.pad) * 4;
        [self.rgba[i], self.rgba[i + 1], self.rgba[i + 2]]
    }

    /// Découpe la photo selon `mask`, bord lissé sur `soft` points et débarrassé du blanc qui a déteint.
    fn cut(&self, mask: &[bool], soft: usize) -> Option<CutOut> {
        let (w, h) = (self.w, self.h);
        // Deux moyennes de suite : le bord suit la boîte et non les carrés de la compression.
        let window = ((2 * soft + 1) * (2 * soft + 1)) as f32;
        let first = counts(mask, w, h, soft);
        let smooth: Vec<bool> = first.iter().map(|c| *c as f32 / window > 0.5).collect();
        let second = counts(&smooth, w, h, soft);
        let alpha: Vec<f32> = second.iter().map(|c| ((*c as f32 / window - 0.5) / 0.35).clamp(0.0, 1.0)).collect();

        let visible = |x: usize, y: usize| alpha[y * w + x] > 0.02;
        let (mut left, mut top, mut right, mut bottom) = (w, h, 0, 0);
        for y in 0..h {
            for x in 0..w {
                if visible(x, y) {
                    (left, right) = (left.min(x), right.max(x));
                    (top, bottom) = (top.min(y), bottom.max(y));
                }
            }
        }
        if right <= left || bottom <= top {
            return None;
        }
        // Le cœur du produit donne la vraie couleur des points du bord, mêlés au blanc du fond.
        let reach = 2 * soft;
        let core = erode(&smooth, w, h, reach);
        let (width, height) = (right - left + 1, bottom - top + 1);
        let mut rgba = Vec::with_capacity(width * height * 4);
        for y in top..=bottom {
            for x in left..=right {
                let i = y * w + x;
                let mut colour = self.colour(x, y);
                let mut a = alpha[i];
                if a > 0.0 && !core[i] {
                    if let Some(inner) = self.inner_colour(&core, x, y, reach + soft) {
                        (colour, a) = unmix(colour, inner, a);
                    }
                }
                rgba.extend_from_slice(&colour);
                rgba.push((a * 255.0).round() as u8);
            }
        }
        Some(CutOut { rgba, width, height })
    }

    /// Couleur moyenne du cœur du produit autour d'un point du bord.
    fn inner_colour(&self, core: &[bool], x: usize, y: usize, reach: usize) -> Option<[f32; 3]> {
        let mut sum = [0u32; 3];
        let mut seen = 0u32;
        for j in y.saturating_sub(reach)..=(y + reach).min(self.h - 1) {
            for i in x.saturating_sub(reach)..=(x + reach).min(self.w - 1) {
                if core[j * self.w + i] {
                    let c = self.colour(i, j);
                    (0..3).for_each(|k| sum[k] += u32::from(c[k]));
                    seen += 1;
                }
            }
        }
        (seen > 0).then(|| sum.map(|s| s as f32 / seen as f32))
    }
}

/// Point du bord : `colour` = produit × part + blanc × (1 − part). Rend la couleur du produit et sa part.
/// Une boîte claire ne se distingue pas du blanc : son bord reste tel quel.
fn unmix(colour: [u8; 3], inner: [f32; 3], alpha: f32) -> ([u8; 3], f32) {
    let k = (0..3).min_by(|a, b| inner[*a].total_cmp(&inner[*b])).unwrap_or(0);
    let room = 255.0 - inner[k];
    if room < 60.0 {
        return (colour, alpha);
    }
    let share = ((255.0 - f32::from(colour[k])) / room).clamp(0.0, 1.0);
    // Sous un tiers de blanc, c'est un détail de la boîte : on n'y touche pas.
    if share > 0.67 {
        return (colour, alpha);
    }
    let clean = std::array::from_fn(|c| {
        let own = (f32::from(colour[c]) - 255.0 * (1.0 - share)) / share.max(0.15);
        // Entre la couleur retrouvée et celle du cœur, plus sûre quand presque tout est blanc.
        (own * share + inner[c] * (1.0 - share)).clamp(0.0, 255.0).round() as u8
    });
    (clean, alpha * (share * 1.2).min(1.0))
}

/// Pose la pastille sur le coin haut droit du produit.
fn with_badge(body: &CutOut, badge: &CutOut) -> CutOut {
    let size = (body.height as f32 * 0.28).round() as usize;
    let out = size / 4;
    let (width, height) = (body.width + out, body.height + out);
    let mut rgba = vec![0u8; width * height * 4];
    for y in 0..body.height {
        let from = y * body.width * 4;
        rgba[(y + out) * width * 4..][..body.width * 4].copy_from_slice(&body.rgba[from..from + body.width * 4]);
    }
    let step = badge.width as f32 / size as f32;
    for y in 0..size {
        for x in 0..size {
            let [r, g, b, a] = average(badge, x as f32 * step, y as f32 * badge.height as f32 / size as f32, step.max(1.0));
            let at = (y * width + width - size + x) * 4;
            let under: [f32; 4] = std::array::from_fn(|k| f32::from(rgba[at + k]));
            let (top, below) = (a / 255.0, under[3] / 255.0 * (1.0 - a / 255.0));
            let total = top + below;
            if total > 0.0 {
                for (k, c) in [r, g, b].into_iter().enumerate() {
                    rgba[at + k] = ((c * top + under[k] * below) / total).round() as u8;
                }
                rgba[at + 3] = (total * 255.0).round() as u8;
            }
        }
    }
    CutOut { rgba, width, height }
}

/// Couleur moyenne d'un carré de `size` points de l'image, à partir de (`x`, `y`).
fn average(image: &CutOut, x: f32, y: f32, size: f32) -> [f32; 4] {
    let (x0, y0) = ((x as usize).min(image.width - 1), (y as usize).min(image.height - 1));
    let (x1, y1) = (((x + size).ceil() as usize).clamp(x0 + 1, image.width), ((y + size).ceil() as usize).clamp(y0 + 1, image.height));
    let mut sum = [0f32; 4];
    for j in y0..y1 {
        for i in x0..x1 {
            let p = &image.rgba[(j * image.width + i) * 4..][..4];
            let a = f32::from(p[3]);
            (0..3).for_each(|k| sum[k] += f32::from(p[k]) * a);
            sum[3] += a;
        }
    }
    let a = sum[3].max(f32::MIN_POSITIVE);
    [sum[0] / a, sum[1] / a, sum[2] / a, sum[3] / ((x1 - x0) * (y1 - y0)) as f32]
}

#[cfg(test)]
mod tests {
    use super::*;

    const SIZE: usize = 400;

    struct Photo(Vec<u8>);

    impl Photo {
        fn blank(colour: [u8; 3]) -> Self {
            Photo([colour[0], colour[1], colour[2], 255].repeat(SIZE * SIZE))
        }

        /// Peint les points pour lesquels `inside` est vrai.
        fn paint(mut self, colour: [u8; 3], inside: impl Fn(f32, f32) -> bool) -> Self {
            for y in 0..SIZE {
                for x in 0..SIZE {
                    if inside(x as f32, y as f32) {
                        self.0[(y * SIZE + x) * 4..][..3].copy_from_slice(&colour);
                    }
                }
            }
            self
        }

        fn cut(&self) -> Option<CutOut> {
            cut_out_product(&self.0, SIZE)
        }
    }

    fn square(left: f32, top: f32, right: f32, bottom: f32) -> impl Fn(f32, f32) -> bool {
        move |x, y| (left..right).contains(&x) && (top..bottom).contains(&y)
    }

    fn at(cut: &CutOut, x: usize, y: usize) -> [u8; 4] {
        cut.rgba[(y * cut.width + x) * 4..][..4].try_into().unwrap()
    }

    fn close_to(a: usize, b: usize) -> bool {
        a.abs_diff(b) <= 4
    }

    #[test]
    fn the_product_is_cropped_and_its_background_removed() {
        // Une bande penchée : ses coins laissent voir le fond.
        let cut = Photo::blank([255; 3]).paint([20, 30, 60], |x, y| (100.0..300.0).contains(&x) && (y - 200.0 - x / 5.0).abs() < 80.0).cut().unwrap();
        assert!(close_to(cut.width, 200) && close_to(cut.height, 200), "{}x{}", cut.width, cut.height);
        assert_eq!(at(&cut, cut.width / 2, cut.height / 2), [20, 30, 60, 255]);
        assert_eq!(at(&cut, 2, cut.height - 3)[3], 0);
        // Aucun liseré blanc : ce qui se voit garde la couleur de la boîte.
        let bright = cut.rgba.chunks(4).filter(|p| p[3] > 60 && p[0] > 150).count();
        assert_eq!(bright, 0);
    }

    #[test]
    fn white_printed_on_the_product_stays() {
        let photo = Photo::blank([255; 3])
            .paint([30, 90, 160], square(80.0, 80.0, 320.0, 320.0))
            .paint([255; 3], square(150.0, 150.0, 250.0, 250.0));
        let cut = photo.cut().unwrap();
        assert_eq!(at(&cut, cut.width / 2, cut.height / 2), [255; 4]);
    }

    #[test]
    fn the_background_does_not_enter_through_a_gap_in_the_edge() {
        let photo = Photo::blank([255; 3])
            .paint([240, 60, 60], square(80.0, 80.0, 320.0, 320.0))
            .paint([255; 3], square(90.0, 90.0, 310.0, 310.0))
            .paint([255; 3], square(300.0, 197.0, 321.0, 203.0));
        let cut = photo.cut().unwrap();
        assert!(close_to(cut.width, 240) && close_to(cut.height, 240), "{}x{}", cut.width, cut.height);
        assert_eq!(at(&cut, cut.width / 2, cut.height / 2), [255; 4]);
    }

    #[test]
    fn a_notch_eaten_into_a_white_box_is_filled() {
        let notch = square(240.0, 180.0, 321.0, 220.0);
        let white_box = Photo::blank([255; 3]).paint([240; 3], square(80.0, 80.0, 320.0, 320.0)).paint([255; 3], &notch).cut().unwrap();
        assert_eq!(at(&white_box, white_box.width - 40, white_box.height / 2)[3], 255);
        // Sur une boîte de couleur, le même creux fait partie de sa forme.
        let blue_box = Photo::blank([255; 3]).paint([30, 60, 160], square(80.0, 80.0, 320.0, 320.0)).paint([255; 3], &notch).cut().unwrap();
        assert_eq!(at(&blue_box, blue_box.width - 40, blue_box.height / 2)[3], 0);
    }

    #[test]
    fn the_case_badge_sits_on_the_corner() {
        let disc = |x: f32, y: f32| (x - 340.0).hypot(y - 200.0) < 35.0;
        let photo = Photo::blank([255; 3])
            .paint([200, 120, 20], square(20.0, 100.0, 240.0, 300.0))
            .paint([0; 3], disc)
            .paint([255; 3], square(330.0, 190.0, 350.0, 210.0));
        let cut = photo.cut().unwrap();
        // Sans le vide qui les séparait, et la pastille en haut à droite.
        assert!(cut.width < 245, "{}", cut.width);
        let badge = cut.height * 28 / 100 / 2;
        assert!(at(&cut, cut.width - badge / 2, badge)[0] < 40);
        assert_eq!(at(&cut, 20, cut.height - 20), [200, 120, 20, 255]);
        assert_eq!(at(&cut, 2, 2)[3], 0);
    }

    #[test]
    fn a_colourful_disc_is_not_a_badge() {
        let photo = Photo::blank([255; 3])
            .paint([200, 120, 20], square(20.0, 100.0, 240.0, 300.0))
            .paint([200, 0, 0], |x, y| (x - 340.0).hypot(y - 200.0) < 35.0);
        let cut = photo.cut().unwrap();
        assert!(close_to(cut.width, 355), "{}", cut.width);
    }

    #[test]
    fn a_photo_without_white_background_is_left_alone() {
        assert_eq!(Photo::blank([90, 40, 40]).cut(), None);
        assert_eq!(cut_out_product(&[], 0), None);
        assert_eq!(cut_out_product(&[255; 40], 4), None);
        // Rien que du blanc : aucun produit à montrer.
        assert_eq!(Photo::blank([255; 3]).cut(), None);
    }
}
