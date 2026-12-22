//! Couleurs du style « Vitrine » : l'app prend la teinte dominante de la carte montrée.
//!
//! Calculées ici pour qu'Android et l'iPhone affichent exactement les mêmes.

/// Fond et couleur du prix géant, en 0xRRGGBB.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct CardTone {
    /// Fond de l'écran : toujours assez foncé pour du texte blanc.
    pub ground: u32,
    /// Même teinte, plus claire : le prix géant derrière la carte (décoratif).
    pub glow: u32,
}

/// Contraste du texte blanc sur le fond : au-dessus des 4,5:1 demandés pour le petit texte, avec
/// de la marge pour les textes légèrement transparents.
const LIGHT_MODE_CONTRAST: f32 = 7.0;
const DARK_MODE_CONTRAST: f32 = 13.0;
/// Écart entre le prix géant et le fond : visible, sans concurrencer la carte.
const GLOW_CONTRAST: f32 = 2.0;
const HUE_BINS: usize = 24;

/// Teinte dominante d'une image de carte (pixels RGBA, ligne par ligne, `width` par ligne).
/// Le cadre est ignoré : jaune sur les anciennes cartes, gris sur les récentes, il donnerait la
/// même couleur à toutes. Une image vide ou sans couleur donne un gris bleuté.
pub fn card_tone(rgba: &[u8], width: usize, dark: bool) -> CardTone {
    let (hue, saturation) = dominant_hue(rgba, width).unwrap_or((215.0, 0.16));
    let ground_contrast = if dark { DARK_MODE_CONTRAST } else { LIGHT_MODE_CONTRAST };
    let ground = lightest(hue, saturation, |c| contrast(1.0, luminance(c)) >= ground_contrast);
    let base = luminance(ground);
    let glow = lightest(hue, saturation * 0.9, |c| (luminance(c) + 0.05) / (base + 0.05) <= GLOW_CONTRAST);
    CardTone { ground: pack(ground), glow: pack(glow) }
}

fn dominant_hue(rgba: &[u8], width: usize) -> Option<(f32, f32)> {
    let height = rgba.len() / 4 / width.max(1);
    if width == 0 || height == 0 {
        return None;
    }
    let (left, right) = (width * 9 / 100, width - width * 9 / 100);
    let (top, bottom) = (height * 10 / 100, height - height * 12 / 100);
    let mut weight = [0f32; HUE_BINS];
    let mut hue_x = [0f32; HUE_BINS];
    let mut hue_y = [0f32; HUE_BINS];
    let mut sat = [0f32; HUE_BINS];
    let mut seen = 0f32;
    for y in top..bottom.max(top + 1).min(height) {
        for x in left..right.max(left + 1).min(width) {
            let i = (y * width + x) * 4;
            if rgba[i + 3] < 128 {
                continue;
            }
            seen += 1.0;
            let c = [rgba[i], rgba[i + 1], rgba[i + 2]].map(|v| f32::from(v) / 255.0);
            let (h, s, l) = to_hsl(c);
            // Presque gris, noir ou blanc : pas une couleur de l'illustration.
            let chroma = s * (1.0 - (2.0 * l - 1.0).abs());
            if chroma < 0.14 {
                continue;
            }
            let bin = ((h / 360.0 * HUE_BINS as f32) as usize).min(HUE_BINS - 1);
            weight[bin] += chroma;
            hue_x[bin] += h.to_radians().cos() * chroma;
            hue_y[bin] += h.to_radians().sin() * chroma;
            sat[bin] += s * chroma;
        }
    }
    let around = |values: &[f32; HUE_BINS], i: usize| {
        values[(i + HUE_BINS - 1) % HUE_BINS] + values[i] + values[(i + 1) % HUE_BINS]
    };
    let best = (0..HUE_BINS).max_by(|a, b| around(&weight, *a).total_cmp(&around(&weight, *b)))?;
    let total = around(&weight, best);
    if seen == 0.0 || total < seen * 0.02 {
        return None;
    }
    let hue = around(&hue_y, best).atan2(around(&hue_x, best)).to_degrees().rem_euclid(360.0);
    Some((hue, (around(&sat, best) / total).clamp(0.45, 0.72)))
}

/// La couleur la plus claire de cette teinte qui respecte la condition.
fn lightest(hue: f32, saturation: f32, fits: impl Fn([f32; 3]) -> bool) -> [f32; 3] {
    let (mut low, mut high) = (0.0f32, 1.0f32);
    for _ in 0..18 {
        let mid = (low + high) / 2.0;
        if fits(quantize(from_hsl(hue, saturation, mid))) {
            low = mid;
        } else {
            high = mid;
        }
    }
    quantize(from_hsl(hue, saturation, low))
}

fn to_hsl([r, g, b]: [f32; 3]) -> (f32, f32, f32) {
    let (max, min) = (r.max(g).max(b), r.min(g).min(b));
    let (l, d) = ((max + min) / 2.0, max - min);
    if d <= f32::EPSILON {
        return (0.0, 0.0, l);
    }
    let s = d / (1.0 - (2.0 * l - 1.0).abs()).max(1e-6);
    let h = if max == r {
        (g - b) / d
    } else if max == g {
        (b - r) / d + 2.0
    } else {
        (r - g) / d + 4.0
    };
    ((h * 60.0).rem_euclid(360.0), s.min(1.0), l)
}

fn from_hsl(h: f32, s: f32, l: f32) -> [f32; 3] {
    let a = s * l.min(1.0 - l);
    [0.0, 8.0, 4.0].map(|n| {
        let k = (n + h / 30.0) % 12.0;
        l - a * (k - 3.0).min(9.0 - k).clamp(-1.0, 1.0)
    })
}

/// Arrondi à 8 bits par couleur, pour vérifier le contraste de la couleur réellement affichée.
fn quantize(c: [f32; 3]) -> [f32; 3] {
    c.map(|v| (v * 255.0).round() / 255.0)
}

fn pack(c: [f32; 3]) -> u32 {
    c.iter().fold(0, |acc, v| (acc << 8) | (v * 255.0).round() as u32)
}

fn luminance(c: [f32; 3]) -> f32 {
    let [r, g, b] = c.map(|v| if v <= 0.040_45 { v / 12.92 } else { ((v + 0.055) / 1.055).powf(2.4) });
    0.2126 * r + 0.7152 * g + 0.0722 * b
}

fn contrast(a: f32, b: f32) -> f32 {
    (a.max(b) + 0.05) / (a.min(b) + 0.05)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn unpack(c: u32) -> [f32; 3] {
        [c >> 16 & 255, c >> 8 & 255, c & 255].map(|v| v as f32 / 255.0)
    }

    /// Carte de 40 × 56 : cadre d'une couleur, illustration d'une autre.
    fn card(border: [u8; 3], art: [u8; 3]) -> Vec<u8> {
        let mut px = Vec::new();
        for y in 0..56 {
            for x in 0..40 {
                let edge = !(3..37).contains(&x) || !(4..52).contains(&y);
                let c = if edge { border } else { art };
                px.extend([c[0], c[1], c[2], 255]);
            }
        }
        px
    }

    #[test]
    fn white_text_stays_readable_on_every_hue() {
        for hue in (0..360).step_by(15) {
            let art = from_hsl(hue as f32, 0.9, 0.55).map(|v| (v * 255.0) as u8);
            for dark in [false, true] {
                let tone = card_tone(&card([230, 200, 60], art), 40, dark);
                let ground = luminance(unpack(tone.ground));
                let wanted = if dark { DARK_MODE_CONTRAST } else { LIGHT_MODE_CONTRAST };
                assert!(contrast(1.0, ground) >= wanted, "teinte {hue}, sombre {dark}");
                let glow = contrast(luminance(unpack(tone.glow)), ground);
                assert!((1.8..=2.01).contains(&glow), "teinte {hue} : prix géant {glow}");
                let (h, ..) = to_hsl(unpack(tone.ground));
                let gap = (h - hue as f32).rem_euclid(360.0);
                assert!(gap.min(360.0 - gap) < 8.0, "teinte {hue} devenue {h}");
            }
        }
    }

    #[test]
    fn the_yellow_frame_does_not_win_over_the_art() {
        let tone = card_tone(&card([255, 215, 40], [30, 90, 220]), 40, false);
        let (h, ..) = to_hsl(unpack(tone.ground));
        assert!((205.0..235.0).contains(&h), "{h}");
    }

    #[test]
    fn grey_or_empty_images_fall_back_to_slate() {
        let slate = card_tone(&[], 0, false);
        assert_eq!(card_tone(&card([200, 200, 200], [120, 120, 120]), 40, false), slate);
        assert_eq!(card_tone(&[1, 2, 3], 4, false), slate);
        assert!(contrast(1.0, luminance(unpack(slate.ground))) >= LIGHT_MODE_CONTRAST);
    }
}
