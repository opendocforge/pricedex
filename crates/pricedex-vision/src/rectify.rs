use image::{DynamicImage, Rgb, RgbImage};

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Point2f {
    pub x: f32,
    pub y: f32,
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct CardQuad {
    pub top_left: Point2f,
    pub top_right: Point2f,
    pub bottom_right: Point2f,
    pub bottom_left: Point2f,
}

/// Computes a 3x3 projective homography mapping destination rectangle `(0..out_w, 0..out_h)`
/// back into source coordinates defined by `quad`, then bilinearly warps the image to a
/// canonical `63:88` trading card image.
pub fn rectify_card_perspective(
    img: &DynamicImage,
    quad: &CardQuad,
    out_w: u32,
    out_h: u32,
) -> DynamicImage {
    let dst = [
        Point2f { x: 0.0, y: 0.0 },
        Point2f {
            x: (out_w - 1) as f32,
            y: 0.0,
        },
        Point2f {
            x: (out_w - 1) as f32,
            y: (out_h - 1) as f32,
        },
        Point2f {
            x: 0.0,
            y: (out_h - 1) as f32,
        },
    ];
    let src = [
        quad.top_left,
        quad.top_right,
        quad.bottom_right,
        quad.bottom_left,
    ];

    let Some(h_mat) = compute_homography(&dst, &src) else {
        return img.resize_exact(out_w, out_h, image::imageops::FilterType::Triangle);
    };

    let rgb = img.to_rgb8();
    let (sw, sh) = rgb.dimensions();
    let mut out = RgbImage::new(out_w, out_h);

    for y in 0..out_h {
        let yf = y as f64;
        for x in 0..out_w {
            let xf = x as f64;
            let denom = h_mat[6] * xf + h_mat[7] * yf + 1.0;
            if denom.abs() < 1e-8 {
                continue;
            }
            let sx = (h_mat[0] * xf + h_mat[1] * yf + h_mat[2]) / denom;
            let sy = (h_mat[3] * xf + h_mat[4] * yf + h_mat[5]) / denom;
            out.put_pixel(x, y, sample_bilinear(&rgb, sw, sh, sx, sy));
        }
    }

    DynamicImage::ImageRgb8(out)
}

fn sample_bilinear(img: &RgbImage, w: u32, h: u32, sx: f64, sy: f64) -> Rgb<u8> {
    let x = sx.clamp(0.0, (w - 1) as f64);
    let y = sy.clamp(0.0, (h - 1) as f64);
    let x0 = x.floor() as u32;
    let y0 = y.floor() as u32;
    let x1 = (x0 + 1).min(w - 1);
    let y1 = (y0 + 1).min(h - 1);
    let fx = x - x0 as f64;
    let fy = y - y0 as f64;

    let p00 = img.get_pixel(x0, y0).0;
    let p10 = img.get_pixel(x1, y0).0;
    let p01 = img.get_pixel(x0, y1).0;
    let p11 = img.get_pixel(x1, y1).0;

    let mut out = [0u8; 3];
    for c in 0..3 {
        let top = p00[c] as f64 * (1.0 - fx) + p10[c] as f64 * fx;
        let bot = p01[c] as f64 * (1.0 - fx) + p11[c] as f64 * fx;
        out[c] = (top * (1.0 - fy) + bot * fy).round().clamp(0.0, 255.0) as u8;
    }
    Rgb(out)
}

/// Homographie du carré unité (haut-gauche, haut-droit, bas-droit, bas-gauche) vers `quad`.
pub(crate) fn homography_from_unit(quad: &CardQuad) -> Option<[f32; 8]> {
    let p = |x: f32, y: f32| Point2f { x, y };
    let unit = [p(0.0, 0.0), p(1.0, 0.0), p(1.0, 1.0), p(0.0, 1.0)];
    let to = [quad.top_left, quad.top_right, quad.bottom_right, quad.bottom_left];
    compute_homography(&unit, &to).map(|h| h.map(|v| v as f32))
}

/// Direct Linear Transform (8x8 Gaussian elimination) solving 3x3 homography (h8 = 1.0).
fn compute_homography(from: &[Point2f; 4], to: &[Point2f; 4]) -> Option<[f64; 8]> {
    let mut a = [[0.0f64; 9]; 8];
    for i in 0..4 {
        let x = from[i].x as f64;
        let y = from[i].y as f64;
        let u = to[i].x as f64;
        let v = to[i].y as f64;

        let r1 = i * 2;
        a[r1] = [x, y, 1.0, 0.0, 0.0, 0.0, -u * x, -u * y, u];
        let r2 = r1 + 1;
        a[r2] = [0.0, 0.0, 0.0, x, y, 1.0, -v * x, -v * y, v];
    }

    // Gaussian elimination with partial pivoting.
    for col in 0..8 {
        let mut pivot = col;
        let mut max_val = a[col][col].abs();
        for (row, row_vals) in a.iter().enumerate().skip(col + 1) {
            if row_vals[col].abs() > max_val {
                max_val = row_vals[col].abs();
                pivot = row;
            }
        }
        if max_val < 1e-10 {
            return None;
        }
        a.swap(col, pivot);

        let diag = a[col][col];
        for val in &mut a[col][col..9] {
            *val /= diag;
        }
        let pivot_row = a[col];
        for (row, vals) in a.iter_mut().enumerate() {
            if row == col {
                continue;
            }
            let factor = vals[col];
            for (v, p) in vals.iter_mut().zip(pivot_row.iter()).skip(col) {
                *v -= factor * p;
            }
        }
    }

    let mut h = [0.0f64; 8];
    for i in 0..8 {
        h[i] = a[i][8];
    }
    Some(h)
}
