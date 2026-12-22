import Foundation

// Relecture d'un fichier avant import. Mêmes règles que `CollectionImport.kt` sur Android.

enum ImportStage: CaseIterable {
    case ready
    case check
    case missing
}

extension FfiImportRow {
    var stage: ImportStage {
        guard item != nil else { return .missing }
        return quality == .check ? .check : .ready
    }

    /// Cartes à proposer pour une ligne incertaine, la plus probable d'abord.
    var candidates: [FfiImportItem] { [item].compactMap { $0 } + alternatives }
}

/// Une ligne sûre est retenue d'office, sauf si le même exemplaire est déjà dans la collection ; une
/// ligne incertaine attend que l'utilisateur désigne sa carte.
struct ImportReview {
    private(set) var rows: [FfiImportRow]
    private(set) var kept: Set<Int>

    init(rows: [FfiImportRow]) {
        self.rows = rows
        kept = Set(rows.indices.filter { rows[$0].quality == .sure && rows[$0].item?.alreadyOwned == false })
    }

    var cardCount: Int { kept.reduce(0) { $0 + Int(rows[$1].quantity) } }
    var leftCount: Int { rows.count - kept.count }
    var keptRows: [FfiImportRow] { kept.sorted().map { rows[$0] } }

    func lines(_ stage: ImportStage) -> [Int] { rows.indices.filter { rows[$0].stage == stage } }

    /// Premier onglet qui a quelque chose à montrer.
    var firstStage: ImportStage { ImportStage.allCases.first { !lines($0).isEmpty } ?? .ready }

    mutating func toggle(_ index: Int) {
        if kept.remove(index) == nil { kept.insert(index) }
    }

    /// L'utilisateur a désigné sa carte : la ligne devient sûre.
    mutating func choose(_ item: FfiImportItem, for index: Int) {
        rows[index].item = item
        rows[index].quality = .sure
        rows[index].alternatives = []
        kept.insert(index)
    }

    /// Garde la première carte proposée pour toutes les lignes encore à vérifier.
    mutating func acceptAll() {
        for index in lines(.check) {
            if let item = rows[index].item { choose(item, for: index) }
        }
    }
}
