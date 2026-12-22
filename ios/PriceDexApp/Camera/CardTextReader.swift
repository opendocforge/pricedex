import UIKit
import Vision

/// Lecture du texte de la carte redressée (630×880) par zones, comme sur Android :
/// bande du haut (nom, PV), bande du bas (numéro, code de série) et carte entière.
/// Le résultat suit le format `[HEADER]` / `[FOOTER]` / `[BODY]` attendu par `identify_card`.
enum CardTextReader {
    struct Reading {
        let tagged: String
        /// Nom lu en haut de la carte, pour préremplir la recherche.
        let name: String?
        /// Numéro « 199/165 » lu en bas de la carte.
        let number: String?
    }

    /// Langues des cartes en alphabet latin : leurs accents et leurs mots.
    private static let latinLanguages = ["fr-FR", "en-US", "de-DE", "it-IT", "es-ES"]

    static func read(_ card: CGImage) -> Reading {
        let w = card.width
        let h = card.height
        guard w >= 48, h >= 64 else { return Reading(tagged: "", name: nil, number: nil) }

        let headerH = min(max(Int(Double(h) * 0.17), 32), h)
        let footerY = max(min(Int(Double(h) * 0.83), h - 32), 0)
        let header = card.cropping(to: CGRect(x: 0, y: 0, width: w, height: headerH)).map { upscale($0, targetWidth: 1260) }
        let footer = card.cropping(to: CGRect(x: 0, y: footerY, width: w, height: h - footerY)).map { upscale($0, targetWidth: 1600) }

        var headerText = header.map { recognize($0, languages: latinLanguages) } ?? ""
        // Les noms japonais (kana, kanji) demandent une seconde lecture en japonais.
        if let header {
            let japanese = recognize(header, languages: ["ja-JP"])
            if japanese.contains(where: isJapanese) {
                headerText = [japanese, headerText].filter { !$0.isEmpty }.joined(separator: "\n")
            }
        }
        let footerText = footer.map { recognize($0, languages: ["en-US"]) } ?? ""
        let bodyText = recognize(card, languages: latinLanguages)

        var tagged = ""
        if !headerText.isEmpty { tagged += "[HEADER]\n\(headerText)\n" }
        if !footerText.isEmpty { tagged += "[FOOTER]\n\(footerText)\n" }
        if !bodyText.isEmpty { tagged += "[BODY]\n\(bodyText)\n" }
        return Reading(
            tagged: tagged.trimmingCharacters(in: .whitespacesAndNewlines),
            name: likelyName(headerText),
            number: firstNumber(footerText) ?? firstNumber(bodyText)
        )
    }

    /// Lit tout le texte d'une image : étiquette d'un boîtier, emballage d'un produit scellé.
    static func plainText(_ image: UIImage) -> String {
        image.cgImage.map { recognize($0, languages: ["fr-FR", "en-US"]) } ?? ""
    }

    private static func recognize(_ image: CGImage, languages: [String]) -> String {
        let request = VNRecognizeTextRequest()
        request.recognitionLevel = .accurate
        request.usesLanguageCorrection = false
        request.recognitionLanguages = languages
        let handler = VNImageRequestHandler(cgImage: image, options: [:])
        do {
            try handler.perform([request])
        } catch {
            return ""
        }
        let lines = (request.results ?? []).compactMap { $0.topCandidates(1).first?.string }
        return lines.joined(separator: "\n").trimmingCharacters(in: .whitespacesAndNewlines)
    }

    /// Agrandit une bande pour que le petit texte (numéro, code) soit lisible.
    private static func upscale(_ image: CGImage, targetWidth: Int) -> CGImage {
        let ratio = min(max(Double(targetWidth) / Double(max(image.width, 1)), 1.0), 3.2)
        guard ratio > 1.01 else { return image }
        let size = CGSize(width: Double(image.width) * ratio, height: Double(image.height) * ratio)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        let rendered = UIGraphicsImageRenderer(size: size, format: format).image { context in
            context.cgContext.interpolationQuality = .high
            UIImage(cgImage: image).draw(in: CGRect(origin: .zero, size: size))
        }
        return rendered.cgImage ?? image
    }

    private static func isJapanese(_ ch: Character) -> Bool {
        ch.unicodeScalars.contains { s in
            (0x3040...0x30FF).contains(s.value) || (0x4E00...0x9FFF).contains(s.value)
        }
    }

    private static let noiseLines: Set<String> = ["BASE", "BASIC", "NIVEAU 1", "NIVEAU 2", "STAGE 1", "STAGE 2", "DRESSEUR", "TRAINER"]

    /// Première ligne de l'en-tête qui ressemble à un nom (au moins trois lettres).
    private static func likelyName(_ header: String) -> String? {
        for raw in header.split(separator: "\n") {
            let line = raw.trimmingCharacters(in: .whitespaces)
            guard !noiseLines.contains(line.uppercased()) else { continue }
            let letters = line.filter { $0.isLetter }
            if letters.count >= 3 && !line.uppercased().hasPrefix("PV") && !line.uppercased().hasPrefix("HP") {
                // Retire « PV 120 » collé au nom.
                let cleaned = line.replacingOccurrences(of: #"\s*(PV|HP)\s*\d+.*$"#, with: "", options: [.regularExpression, .caseInsensitive])
                return cleaned.isEmpty ? line : cleaned
            }
        }
        return nil
    }

    private static func firstNumber(_ text: String) -> String? {
        guard let range = text.range(of: #"[A-Z]{0,4}\d{1,4}\s*/\s*[A-Z]{0,4}\d{2,4}"#, options: .regularExpression) else { return nil }
        return text[range].replacingOccurrences(of: " ", with: "")
    }
}
