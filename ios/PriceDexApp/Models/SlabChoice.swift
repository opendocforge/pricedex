import Foundation

/// Gradation retenue pour la carte scannée. `grade` vide : à choisir avant d'ajouter.
struct SlabChoice: Equatable {
    let company: String
    var grade: Float?
    let cert: String?

    init(company: String, grade: Float?, cert: String? = nil) {
        self.company = company
        self.grade = grade
        self.cert = cert
    }

    init(_ label: FfiSlabLabel, grade: Float? = nil) {
        company = label.company
        self.grade = grade ?? label.grade
        cert = label.certNumber
    }

    /// Notes proposées à l'ajout, même pour une carte sans cote.
    static let usual = [("PSA", 9), ("PSA", 10), ("PCA", 9.5), ("BGS", 9.5), ("CGC", 10)]
        .map { SlabChoice(company: $0.0, grade: Float($0.1)) }

    /// Celle lue par le scanner d'abord, elle porte aussi le certificat.
    static func options(read: SlabChoice?) -> [SlabChoice] {
        guard let read else { return usual }
        return [read] + usual.filter { $0.title != read.title }
    }

    var title: String { grade.map { "\(company) \(gradeText($0))" } ?? company }

    /// Notes à proposer ; la note lue vient en premier, pour la voir sans faire défiler.
    static func grades(for label: FfiSlabLabel) -> [Float] {
        let all: [Float] = [10, 9.5, 9, 8.5, 8, 7.5, 7, 6, 5, 4, 3, 2, 1]
        guard let read = label.grade else { return all }
        return [read] + all.filter { $0 != read }
    }
}

/// Écrite comme sur les étiquettes : 10, 9.5.
func gradeText(_ grade: Float) -> String {
    grade.rounded() == grade ? String(Int(grade)) : String(grade)
}

extension FfiCardDetail {
    /// Cote de la carte dans la note retenue.
    func gradedPrice(_ slab: SlabChoice) -> FfiGradedEstimate? {
        gradedEstimates.first { $0.company == slab.company && $0.grade == slab.grade }
    }

}
