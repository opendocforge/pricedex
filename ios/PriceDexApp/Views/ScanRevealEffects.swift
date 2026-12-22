import SwiftUI

/// Les trois animations proposées quand le scanner trouve une carte ; le choix se fait dans Plus.
/// Mêmes effets et mêmes durées que sur Android (`ScanFoundEffects.kt`).
enum RevealStyle: String, CaseIterable, Identifiable {
    case holo
    case burst
    case scan

    static let storageKey = "scan_reveal_style"

    var id: String { rawValue }

    var label: String {
        switch self {
        case .holo: return "Holo"
        case .burst: return tr("Éclat")
        case .scan: return tr("Révélation")
        }
    }

    var summary: String {
        switch self {
        case .holo: return tr("La carte monte en 3D, un halo arc-en-ciel tourne autour et un reflet holographique la traverse.")
        case .burst: return tr("La carte jaillit avec un rebond, une onde dorée part de son centre et des confettis retombent.")
        case .scan: return tr("Un trait lumineux balaie la carte et la dévoile, puis le viseur se referme sur elle.")
        }
    }
}

private let pepiteGold = Color(hex: 0xF5B82E)
private let pepiteGoldLight = Color(hex: 0xFFD970)
private let scanMint = Color(hex: 0x2EE6A6)
private let holoColors: [Color] = [
    Color(hex: 0x3FE0FF), Color(hex: 0x8A7BFF), Color(hex: 0xFF5FCB), Color(hex: 0xFFD45C), Color(hex: 0x3FE0FF)
]

// MARK: - Courbes

private func clamp01(_ x: Double) -> Double { min(1, max(0, x)) }

/// Avancement 0 → 1 d'une étape qui commence après `delay` secondes et dure `duration`.
private func phase(_ elapsed: Double, delay: Double = 0, duration: Double) -> Double {
    clamp01((elapsed - delay) / duration)
}

private func easeOutExpo(_ x: Double) -> Double { x >= 1 ? 1 : 1 - pow(2, -10 * x) }

private func easeOutCubic(_ x: Double) -> Double { 1 - pow(1 - x, 3) }

private func easeInOutCubic(_ x: Double) -> Double {
    x < 0.5 ? 4 * x * x * x : 1 - pow(-2 * x + 2, 3) / 2
}

/// Léger dépassement avant de se poser.
private func easeOutBack(_ x: Double) -> Double {
    let c1 = 1.70158
    let c3 = c1 + 1
    return 1 + c3 * pow(x - 1, 3) + c1 * pow(x - 1, 2)
}

/// Ressort amorti de 0 à 1 (avec dépassement si `damping` < 1).
private func springValue(_ t: Double, damping: Double, response: Double) -> Double {
    guard t > 0 else { return 0 }
    let w = 2 * Double.pi / response
    let wd = w * sqrt(max(0.0001, 1 - damping * damping))
    return 1 - exp(-damping * w * t) * cos(wd * t)
}

// MARK: - Confettis

private struct Confetto {
    let vx: Double
    let vy: Double
    let size: Double
    let color: Color
    let shape: Int // 0 rectangle, 1 rond, 2 étoile
    let spin: Double
    let delay: Double
}

/// Générateur pseudo-aléatoire à graine : les mêmes confettis pour la même carte.
private struct SplitMix64: RandomNumberGenerator {
    var state: UInt64
    mutating func next() -> UInt64 {
        state &+= 0x9E3779B97F4A7C15
        var z = state
        z = (z ^ (z >> 30)) &* 0xBF58476D1CE4E5B9
        z = (z ^ (z >> 27)) &* 0x94D049BB133111EB
        return z ^ (z >> 31)
    }
}

private func makeConfetti(seed: String) -> [Confetto] {
    var rng = SplitMix64(state: UInt64(truncatingIfNeeded: seed.unicodeScalars.reduce(5381) { ($0 << 5) &+ $0 &+ Int($1.value) }))
    let palette: [Color] = [pepiteGold, pepiteGoldLight, .white, Color(hex: 0xFF6FA8), Color(hex: 0x3FE0FF), Color(hex: 0x8A7BFF)]
    return (0..<44).map { (i: Int) -> Confetto in
        // Surtout vers le haut, en éventail ; quelques-uns sur les côtés.
        let spread = i % 4 == 0 ? 250.0 : 150.0
        let angle = (-90.0 + (Double.random(in: 0..<1, using: &rng) - 0.5) * spread) * Double.pi / 180
        let speed = 0.9 + Double.random(in: 0..<1, using: &rng) * 1.1
        return Confetto(
            vx: cos(angle) * speed,
            vy: sin(angle) * speed,
            size: 4 + Double.random(in: 0..<1, using: &rng) * 5,
            color: palette[i % palette.count],
            shape: i % 3,
            spin: (Double.random(in: 0..<1, using: &rng) - 0.5) * 1440,
            delay: Double.random(in: 0..<1, using: &rng) * 0.08
        )
    }
}

private func sparklePath(center: CGPoint, radius: Double) -> Path {
    var path = Path()
    let inner = radius * 0.32
    for k in 0..<8 {
        let r = k % 2 == 0 ? radius : inner
        let a = Double(k) * Double.pi / 4 - Double.pi / 2
        let p = CGPoint(x: Double(center.x) + cos(a) * r, y: Double(center.y) + sin(a) * r)
        if k == 0 { path.move(to: p) } else { path.addLine(to: p) }
    }
    path.closeSubpath()
    return path
}

// MARK: - Apparition de la carte

/// Apparition de la carte trouvée, dans le style choisi. Recréer la vue (`.id(carte)`) la rejoue.
struct CardReveal<Content: View>: View {
    let style: RevealStyle
    var cornerRadius: CGFloat = 10
    let seed: String
    @ViewBuilder let content: () -> Content

    @State private var start = Date()
    @State private var finished = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private var confetti: [Confetto] { makeConfetti(seed: seed) }

    var body: some View {
        if reduceMotion {
            content()
        } else {
            TimelineView(.animation(minimumInterval: nil, paused: finished)) { timeline in
                let elapsed = finished ? 10 : timeline.date.timeIntervalSince(start)
                effect(elapsed)
            }
            .task {
                start = Date()
                try? await Task.sleep(nanoseconds: 3_300_000_000)
                finished = true
            }
        }
    }

    @ViewBuilder
    private func effect(_ e: Double) -> some View {
        switch style {
        case .holo: holo(e)
        case .burst: burst(e)
        case .scan: scan(e)
        }
    }

    // « Holo » : la carte monte en basculant en 3D puis se pose avec un léger balancement ;
    // un halo arc-en-ciel tourne autour d'elle et un reflet holographique la traverse.
    private func holo(_ e: Double) -> some View {
        let rise = 1 - easeOutExpo(phase(e, duration: 0.7))
        let tilt = 1 - springValue(e, damping: 0.42, response: 0.9)
        let spin = easeOutCubic(phase(e, duration: 2.6)) * 540
        let glow: Double = e < 0.35 ? e / 0.35 : (e < 1.25 ? 1 : 1 - 0.7 * easeInOutCubic(phase(e, delay: 1.25, duration: 1.3)))
        let sheen = easeInOutCubic(phase(e, delay: 0.38, duration: 1.2))
        return content()
            .overlay(holoSheen(sheen).clipShape(RoundedRectangle(cornerRadius: cornerRadius)))
            .background(holoHalo(angle: spin, intensity: glow))
            .scaleEffect(CGFloat(0.82 + 0.18 * (1 - rise)))
            .rotation3DEffect(.degrees(tilt * 26), axis: (x: 1, y: 0, z: 0), perspective: 0.5)
            .rotation3DEffect(.degrees(-tilt * 20), axis: (x: 0, y: 1, z: 0), perspective: 0.5)
            .offset(y: CGFloat(rise * 90))
            .opacity(clamp01(1 - rise * 1.4))
    }

    private func holoHalo(angle: Double, intensity: Double) -> some View {
        ZStack {
            ForEach(0..<6, id: \.self) { i in
                let inflate = 3.0 * (Double(5 - i) + 0.6)
                RoundedRectangle(cornerRadius: cornerRadius + CGFloat(inflate))
                    .stroke(
                        AngularGradient(colors: holoColors, center: .center, angle: .degrees(angle)),
                        lineWidth: 3.9
                    )
                    .padding(CGFloat(-inflate))
                    .opacity(clamp01(intensity * (0.5 - Double(5 - i) * 0.08)))
            }
        }
        .allowsHitTesting(false)
    }

    private func holoSheen(_ progress: Double) -> some View {
        GeometryReader { geo in
            let w = geo.size.width
            let x = w * CGFloat(-0.7 + progress * 2.4)
            LinearGradient(
                stops: [
                    .init(color: .clear, location: 0.30),
                    .init(color: holoColors[0].opacity(0.45), location: 0.38),
                    .init(color: holoColors[2].opacity(0.5), location: 0.45),
                    .init(color: .white.opacity(0.7), location: 0.50),
                    .init(color: holoColors[3].opacity(0.5), location: 0.55),
                    .init(color: holoColors[1].opacity(0.45), location: 0.62),
                    .init(color: .clear, location: 0.70)
                ],
                startPoint: .topLeading,
                endPoint: .bottomTrailing
            )
            .frame(width: w * 1.2, height: geo.size.height * 1.2)
            .offset(x: x - 0.6 * w, y: -0.1 * geo.size.height)
            .blendMode(.screen)
            .opacity(progress > 0 && progress < 1 ? 1 : 0)
        }
        .allowsHitTesting(false)
    }

    // « Éclat » : la carte jaillit avec un rebond, une onde de choc dorée part de son centre et
    // une pluie de confettis retombe autour d'elle.
    private func burst(_ e: Double) -> some View {
        let pop = springValue(e, damping: 0.45, response: 0.42)
        let wave = easeOutCubic(phase(e, duration: 0.95))
        let glow: Double = e < 0.22 ? e / 0.22 : 1 - 0.75 * easeInOutCubic(phase(e, delay: 0.22, duration: 1.4))
        let fall = phase(e, duration: 2.0)
        let flash = clamp01((1 - wave * 3) * 0.8)
        let pieces = confetti
        return content()
            .overlay(
                RoundedRectangle(cornerRadius: cornerRadius)
                    .fill(Color.white.opacity(flash))
                    .allowsHitTesting(false)
            )
            .scaleEffect(CGFloat(0.25 + 0.75 * pop))
            .rotationEffect(.degrees((1 - pop) * -14))
            .opacity(clamp01(pop))
            .background(burstWaves(wave: wave, glow: glow))
            .overlay(
                Canvas { context, size in
                    drawConfetti(&context, size: size, pieces: pieces, progress: fall)
                }
                .allowsHitTesting(false)
            )
    }

    private func burstWaves(wave: Double, glow: Double) -> some View {
        GeometryReader { geo in
            let w = geo.size.width
            let c = CGPoint(x: geo.size.width / 2, y: geo.size.height / 2)
            ZStack {
                Circle()
                    .fill(RadialGradient(colors: [pepiteGold.opacity(0.55 * glow), .clear], center: .center, startRadius: 0, endRadius: w * 1.05))
                    .frame(width: w * 2.1, height: w * 2.1)
                    .position(c)
                ForEach(0..<2, id: \.self) { k in
                    let p = clamp01((wave - Double(k) * 0.18) / (1 - Double(k) * 0.18))
                    let d = 2 * w * CGFloat(0.35 + 1.05 * p)
                    Circle()
                        .stroke((k == 0 ? pepiteGold : Color.white).opacity((1 - p) * 0.85), lineWidth: max(0.5, 4 * (1 - p)))
                        .frame(width: d, height: d)
                        .position(c)
                        .opacity(p > 0 && p < 1 ? 1 : 0)
                }
            }
        }
        .allowsHitTesting(false)
    }

    // « Révélation » : un trait lumineux balaie la carte de haut en bas et la dévoile ; dessous,
    // une trame de scanner. Puis des coins de viseur se referment sur elle et une aura l'entoure.
    private func scan(_ e: Double) -> some View {
        let line = easeInOutCubic(phase(e, delay: 0.12, duration: 1.0))
        let aura = easeInOutCubic(phase(e, delay: 0.7, duration: 1.3))
        let corners = easeOutBack(phase(e, delay: 0.95, duration: 0.65))
        let cornersAlpha: Double = e < 0.95 ? 0 : (e < 1.15 ? (e - 0.95) / 0.2 : (e < 2.05 ? 1 : clamp01(1 - (e - 2.05) / 0.7)))
        return content()
            .mask(
                GeometryReader { geo in
                    Rectangle()
                        .frame(height: geo.size.height * CGFloat(line))
                        .frame(maxHeight: .infinity, alignment: .top)
                }
            )
            .background(scanGrid(line: line))
            .overlay(scanLine(line: line))
            .overlay(viewfinder(progress: corners).opacity(cornersAlpha))
            .background(
                GeometryReader { geo in
                    let r = geo.size.height * 0.8
                    Circle()
                        .fill(RadialGradient(
                            stops: [
                                .init(color: scanMint.opacity(0.4 * aura), location: 0),
                                .init(color: scanMint.opacity(0.12 * aura), location: 0.6),
                                .init(color: .clear, location: 1)
                            ],
                            center: .center,
                            startRadius: 0,
                            endRadius: r
                        ))
                        .frame(width: r * 2, height: r * 2)
                        .position(x: geo.size.width / 2, y: geo.size.height / 2)
                }
                .allowsHitTesting(false)
            )
    }

    /// Partie pas encore lue : fond sombre et trame de scanner, sous le trait.
    private func scanGrid(line: Double) -> some View {
        Canvas { context, size in
            guard line < 1 else { return }
            let top = size.height * CGFloat(line)
            let rect = CGRect(x: 0, y: top, width: size.width, height: size.height - top)
            context.clip(to: Path(rect))
            context.fill(Path(roundedRect: CGRect(origin: .zero, size: size), cornerRadius: cornerRadius), with: .color(Color(hex: 0x0E1A16)))
            let step: CGFloat = 12
            var x = step
            while x < size.width {
                context.stroke(Path { $0.move(to: CGPoint(x: x, y: 0)); $0.addLine(to: CGPoint(x: x, y: size.height)) },
                               with: .color(scanMint.opacity(0.18)), lineWidth: 1)
                x += step
            }
            var y = step
            while y < size.height {
                context.stroke(Path { $0.move(to: CGPoint(x: 0, y: y)); $0.addLine(to: CGPoint(x: size.width, y: y)) },
                               with: .color(scanMint.opacity(0.18)), lineWidth: 1)
                y += step
            }
        }
        .allowsHitTesting(false)
    }

    private func scanLine(line: Double) -> some View {
        GeometryReader { geo in
            let y = geo.size.height * CGFloat(line)
            ZStack {
                Rectangle()
                    .fill(LinearGradient(colors: [.clear, scanMint.opacity(0.45), .clear], startPoint: .top, endPoint: .bottom))
                    .frame(height: 26)
                Capsule()
                    .fill(Color.white)
                    .frame(height: 2.5)
                    .shadow(color: scanMint, radius: 6)
            }
            .frame(width: geo.size.width + 12)
            .position(x: geo.size.width / 2, y: y)
            .opacity(line > 0 && line < 1 ? 1 : 0)
        }
        .allowsHitTesting(false)
    }

    /// Coins de viseur qui se referment sur la carte.
    private func viewfinder(progress: Double) -> some View {
        Canvas { context, size in
            let inset = CGFloat(-6 + (1 - progress) * -22)
            let arm: CGFloat = min(size.width, size.height) * 0.16
            let rect = CGRect(origin: .zero, size: size).insetBy(dx: inset, dy: inset)
            var path = Path()
            // Haut gauche, haut droit, bas droit, bas gauche.
            path.move(to: CGPoint(x: rect.minX, y: rect.minY + arm))
            path.addLine(to: CGPoint(x: rect.minX, y: rect.minY))
            path.addLine(to: CGPoint(x: rect.minX + arm, y: rect.minY))
            path.move(to: CGPoint(x: rect.maxX - arm, y: rect.minY))
            path.addLine(to: CGPoint(x: rect.maxX, y: rect.minY))
            path.addLine(to: CGPoint(x: rect.maxX, y: rect.minY + arm))
            path.move(to: CGPoint(x: rect.maxX, y: rect.maxY - arm))
            path.addLine(to: CGPoint(x: rect.maxX, y: rect.maxY))
            path.addLine(to: CGPoint(x: rect.maxX - arm, y: rect.maxY))
            path.move(to: CGPoint(x: rect.minX + arm, y: rect.maxY))
            path.addLine(to: CGPoint(x: rect.minX, y: rect.maxY))
            path.addLine(to: CGPoint(x: rect.minX, y: rect.maxY - arm))
            context.stroke(path, with: .color(scanMint), style: StrokeStyle(lineWidth: 3, lineCap: .round, lineJoin: .round))
        }
        .allowsHitTesting(false)
    }
}

/// Confettis lancés du centre de la carte, ralentis par l'air et ramenés par la gravité.
private func drawConfetti(_ context: inout GraphicsContext, size: CGSize, pieces: [Confetto], progress: Double) {
    guard progress > 0, progress < 1 else { return }
    let unit = Double(size.width)
    let cx = Double(size.width) / 2
    let cy = Double(size.height) * 0.45
    let alpha: Double = progress < 0.05 ? progress / 0.05 : (progress > 0.65 ? (1 - progress) / 0.35 : 1)
    for p in pieces {
        let t = clamp01((progress - p.delay) / (1 - p.delay)) * 2
        if t <= 0 { continue }
        let drag = (1 - exp(-2.2 * t)) / 2.2
        let x = cx + p.vx * unit * 1.25 * drag
        let y = cy + p.vy * unit * 1.25 * drag + 0.55 * unit * t * t * 0.5
        let color = p.color.opacity(clamp01(alpha))
        var piece = context
        piece.translateBy(x: x, y: y)
        switch p.shape {
        case 0:
            piece.rotate(by: .degrees(p.spin * t))
            piece.fill(Path(CGRect(x: -p.size / 2, y: -p.size / 4, width: p.size, height: p.size / 2)), with: .color(color))
        case 1:
            let r = p.size / 2.6
            piece.fill(Path(ellipseIn: CGRect(x: -r, y: -r, width: r * 2, height: r * 2)), with: .color(color))
        default:
            piece.rotate(by: .degrees(p.spin * t * 0.5))
            piece.fill(sparklePath(center: .zero, radius: p.size * 0.8), with: .color(color))
        }
    }
}
