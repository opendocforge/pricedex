import SwiftUI

/// « Signaler une erreur de prix », puis le merci une fois le formulaire envoyé.
struct PriceReportLink: View {
    let price: ReportedPrice
    @State private var asking = false
    @State private var sentFor: String?

    var body: some View {
        if sentFor == price.catalogId {
            Text("Merci ! Ton signalement part dès que tu as du réseau.")
                .font(.app(.subheadline))
                .foregroundStyle(Obsidian.textSecondary)
                .padding(.vertical, 10)
        } else {
            Button { asking = true } label: {
                Text("Signaler une erreur de prix")
                    .font(.app(.subheadline))
                    .underline()
                    .foregroundStyle(Obsidian.textSecondary)
                    .frame(minHeight: 44)
            }
            .buttonStyle(.plain)
            .sheet(isPresented: $asking) {
                PriceReportSheet(price: price) { report in
                    PriceReports.shared.send(report)
                    sentFor = price.catalogId
                    AccessibilityNotification.Announcement(tr("Merci ! Ton signalement part dès que tu as du réseau.")).post()
                }
            }
        }
    }
}

private struct PriceReportSheet: View {
    @Environment(\.dismiss) private var dismiss
    let price: ReportedPrice
    let onSend: (PriceReport) -> Void
    @State private var reason: PriceReportReason?
    @State private var expected = ""
    @State private var comment = ""

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    Text(verbatim: subject)
                        .font(.app(.body, .semibold))
                        .foregroundStyle(Obsidian.textPrimary)
                    VStack(alignment: .leading, spacing: 6) {
                        Text("Qu'est-ce qui ne va pas ?").font(.app(.footnote)).foregroundStyle(Obsidian.textSecondary)
                        ForEach(PriceReportReason.allCases) { option in reasonRow(option) }
                    }
                    PriceField(title: "Prix attendu en € (facultatif)", text: $expected)
                    VStack(alignment: .leading, spacing: 6) {
                        Text("Précision ou lien (facultatif)").font(.app(.footnote)).foregroundStyle(Obsidian.textSecondary)
                        TextField("", text: $comment, axis: .vertical)
                            .font(.app(.body))
                            .lineLimit(2...5)
                            .foregroundStyle(Obsidian.textPrimary)
                            .padding(12)
                            .background(Obsidian.surface)
                            .overlay(RoundedRectangle(cornerRadius: 10).stroke(Obsidian.border, lineWidth: 1))
                            .clipShape(RoundedRectangle(cornerRadius: 10))
                            .accessibilityLabel("Précision ou lien (facultatif)")
                    }
                    Text("Pépite reçoit l'article, ce prix et ce que tu écris ici. Ni ton nom, ni ton compte, ni ta collection.")
                        .font(.app(.footnote))
                        .foregroundStyle(Obsidian.textMuted)
                }
                .padding(20)
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .background(Obsidian.background)
            .navigationTitle("Signaler une erreur de prix")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Annuler") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Envoyer") { send() }.disabled(reason == nil)
                }
            }
        }
        .presentationDetents([.large])
    }

    private var subject: String {
        guard let cents = price.shownCents, cents > 0 else { return price.name }
        return tr("\(price.name), affiché \(formatEuro(cents))")
    }

    private func reasonRow(_ option: PriceReportReason) -> some View {
        let active = reason == option
        return Button { reason = option } label: {
            HStack(spacing: 10) {
                Image(systemName: active ? "largecircle.fill.circle" : "circle").accessibilityHidden(true)
                Text(verbatim: option.label).font(.app(.body))
                Spacer(minLength: 0)
            }
            .foregroundStyle(Obsidian.textPrimary)
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(active ? .isSelected : [])
    }

    private func send() {
        guard let reason else { return }
        let version = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "?"
        dismiss()
        onSend(PriceReport(price: price, reason: reason, expectedCents: parseEuroCents(expected), comment: comment, version: version))
    }
}
