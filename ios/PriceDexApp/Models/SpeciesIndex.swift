import Foundation

/// Tri de l'index des espèces ; même logique que `SpeciesIndex.kt` sur Android.
enum SpeciesFilter: CaseIterable {
    case all, owned, missing
}

/// Espèces à montrer : par nom français ou anglais sans se soucier des accents, ou par numéro.
func filterSpecies(_ slots: [FfiPokedexSlot], _ filter: SpeciesFilter, query: String) -> [FfiPokedexSlot] {
    let wanted = plainText(query)
    let number = UInt32(wanted.drop { $0 == "#" || $0 == "0" })
    return slots.filter { slot in
        switch filter {
        case .all: break
        case .owned: guard slot.ownedQuantity > 0 else { return false }
        case .missing: guard slot.ownedQuantity == 0 else { return false }
        }
        if wanted.isEmpty { return true }
        if let number { return slot.pokedexNumber == number }
        return plainText(slot.name).contains(wanted) || plainText(slot.nameEn).contains(wanted)
    }
}

private func plainText(_ text: String) -> String {
    text.folding(options: [.diacriticInsensitive, .caseInsensitive], locale: nil).trimmingCharacters(in: .whitespacesAndNewlines)
}
