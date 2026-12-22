import Foundation

/// Rang de rareté, d'après les libellés FR/EN/JP du catalogue (même règle que sur Android).
enum RarityTier { case unknown, common, rare, ultra, top }

func rarityTier(_ rarity: String?) -> RarityTier {
    let r = (rarity ?? "").trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
    if r.isEmpty || ["inconnue", "japonaise", "none", "unconfirmed"].contains(r) { return .unknown }
    let top = ["spéciale", "special art", "hyper", "magnifique", "secret", "secrète", "arc-en-ciel", "rainbow", "mega ultra", "gold"]
    let ultra = [
        "ultra", "double rare", "triple", "illustration rare", "art rare", "super rare", "shiny", "chromatique",
        "radiant", "radieux", "ace", "amazing", "prism", "high-tech", "legend", "lv.x", "vmax", "vstar",
        "holo rare v", "break", "shining", "kagayaku", "classic collection", "collection classique",
    ]
    if top.contains(where: { r.contains($0) }) { return .top }
    if ultra.contains(where: { r.contains($0) }) { return .ultra }
    if r.contains("rare") || r.contains("holo") || r.contains("promo") { return .rare }
    return .common
}
