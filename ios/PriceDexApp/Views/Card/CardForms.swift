import SwiftUI

private func priceText(_ cents: Int64?) -> String {
    guard let cents, cents > 0 else { return "" }
    return String(format: "%.2f", locale: AppLanguage.locale, Double(cents) / 100)
}

private struct PriceField: View {
    let title: String
    @Binding var text: String
    var prompt = ""

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            uiText(title).font(.app(.footnote)).foregroundStyle(Obsidian.textSecondary)
            TextField("", text: $text, prompt: uiText(prompt))
                .font(.app(.body)).monospacedDigit()
                .keyboardType(.decimalPad)
                .foregroundStyle(Obsidian.textPrimary)
                .padding(12)
                .background(Obsidian.surface)
                .overlay(RoundedRectangle(cornerRadius: 10).stroke(Obsidian.border, lineWidth: 1))
                .clipShape(RoundedRectangle(cornerRadius: 10))
                .accessibilityLabel(uiText(title))
        }
    }
}

/// Ajout d'un exemplaire : langue, état, version, note, classeur, quantité et prix payé.
struct AddCopySheet: View {
    @Environment(\.dismiss) private var dismiss
    let detail: FfiCardDetail
    let binders: [FfiBinder]
    let notes: String?
    private let readGrade: SlabChoice?
    let onAdd: (FfiAddCardRequest) -> Void

    @State private var language: String
    @State private var finish: String
    @State private var condition = "NM"
    @State private var grade: SlabChoice?
    @State private var binderId: String?
    @State private var quantity = 1
    @State private var paid: String

    init(
        detail: FfiCardDetail,
        binders: [FfiBinder],
        language: String? = nil,
        finish: String? = nil,
        grade: SlabChoice? = nil,
        notes: String? = nil,
        onAdd: @escaping (FfiAddCardRequest) -> Void
    ) {
        self.detail = detail
        self.binders = binders
        self.notes = notes
        self.onAdd = onAdd
        let version = finish ?? detail.defaultFinish
        let read = grade?.grade == nil ? nil : grade
        readGrade = read
        _grade = State(initialValue: read)
        _language = State(initialValue: language ?? defaultAddLanguage(forCardId: detail.card.setId))
        _finish = State(initialValue: version)
        // Carte gradée : sa cote, ou rien ; jamais le prix de la carte nue.
        let suggested = read.map { detail.gradedPrice($0)?.estimatedEurCents } ?? suggestedCents(detail, finish: version, condition: "NM")
        _paid = State(initialValue: priceText(suggested))
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    choices("Langue") {
                        ForEach(copyLanguages(detail.card.setId, chosen: language), id: \.self) { code in
                            FilterChip(label: "\(languageFlag(code)) \(code)", active: language == code) { language = code }
                                .accessibilityLabel(Text(verbatim: languageName(code, in: AppLanguage.locale)))
                        }
                    }
                    choices("État") {
                        ForEach(detail.conditionPrices, id: \.condition) { option in
                            FilterChip(label: option.condition, active: condition == option.condition) {
                                condition = option.condition
                                // Sans cote, l'état ne propose aucun prix : ne pas écrire « 0,00 ».
                                if let cents = suggestedCents(detail, finish: finish, condition: condition) { paid = priceText(cents) }
                            }
                            .accessibilityLabel(Text(verbatim: conditionName(option.condition)))
                        }
                    }
                    if detail.variantPrices.count > 1 {
                        choices("Version") {
                            ForEach(detail.variantPrices, id: \.finish) { option in
                                FilterChip(label: option.label, active: finish == option.finish) {
                                    finish = option.finish
                                    // Une version sans cote : mieux vaut un champ vide que le prix d'une autre.
                                    paid = priceText(suggestedCents(detail, finish: finish, condition: condition))
                                }
                            }
                        }
                    }
                    choices("Quantité") {
                        ForEach(1..<5, id: \.self) { n in
                            FilterChip(label: "×\(n)", active: quantity == n) { quantity = n }
                        }
                    }
                    choices("Gradation (optionnel)") {
                        FilterChip(label: "Brute", active: grade == nil) { grade = nil }
                        ForEach(SlabChoice.options(read: readGrade), id: \.title) { option in
                            FilterChip(label: option.title, active: grade?.title == option.title) { grade = option }
                        }
                    }
                    if !binders.isEmpty {
                        choices("Classeur (optionnel)") {
                            FilterChip(label: "Aucun", active: binderId == nil) { binderId = nil }
                            ForEach(binders, id: \.id) { binder in
                                FilterChip(label: binder.name, active: binderId == binder.id) { binderId = binder.id }
                            }
                        }
                    }
                    PriceField(title: "Prix payé (€)", text: $paid, prompt: "Ex. 12.50 ou 0 si tirée en booster")
                    HStack(spacing: 8) {
                        FilterChip(label: "0 € (Booster)", active: parseEuroCents(paid) == 0) { paid = "0" }
                        if let market = suggestedCents(detail, finish: finish, condition: "NM") {
                            FilterChip(label: tr("Cote (\(formatEuro(market)))"), active: parseEuroCents(paid) == market) { paid = priceText(market) }
                        }
                    }
                }
                .padding(20)
            }
            .background(Obsidian.background)
            .navigationTitle(Text("Ajouter \(detail.card.name)"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Annuler") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) { Button("Ajouter", action: add) }
            }
        }
    }

    private func choices<Content: View>(_ title: String, @ViewBuilder _ content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            uiText(title).font(.app(.footnote)).foregroundStyle(Obsidian.textSecondary)
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 6, content: content)
            }
        }
    }

    private func add() {
        dismiss()
        onAdd(FfiAddCardRequest(
            catalogId: detail.card.id,
            binderId: binderId,
            language: language,
            finish: finish,
            condition: condition,
            gradedCompany: grade?.company,
            gradedScore: grade?.grade,
            gradedCert: grade?.cert,
            quantity: UInt32(quantity),
            purchasePriceCents: parseEuroCents(paid),
            purchaseCurrency: "EUR",
            notes: notes
        ))
    }
}

/// « Marquer comme vendue », avec les frais, pour le profit net réel.
struct SoldCopySheet: View {
    @Environment(\.dismiss) private var dismiss
    let suggestedCents: Int64
    let onConfirm: (_ soldCents: Int64, _ feesCents: Int64) -> Void
    @State private var price: String
    @State private var fees = "0"

    init(suggestedCents: Int64, onConfirm: @escaping (Int64, Int64) -> Void) {
        self.suggestedCents = suggestedCents
        self.onConfirm = onConfirm
        _price = State(initialValue: priceText(suggestedCents))
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    Text("Indique le prix vendu et les frais (port, commission) pour calculer ton profit net réel.")
                        .font(.app(.subheadline))
                        .foregroundStyle(Obsidian.textSecondary)
                    PriceField(title: "Prix vendu (€)", text: $price)
                    PriceField(title: "Frais port & commissions (€)", text: $fees)
                }
                .padding(20)
            }
            .background(Obsidian.background)
            .navigationTitle("Marquer comme vendue")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Annuler") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    // Un prix illisible bloque la vente plutôt que d'enregistrer un montant inventé.
                    Button("Valider") {
                        guard let sold = parseEuroCents(price) else { return }
                        dismiss()
                        onConfirm(sold, parseEuroCents(fees) ?? 0)
                    }
                    .disabled(parseEuroCents(price) == nil)
                }
            }
        }
        .presentationDetents([.medium])
    }
}
