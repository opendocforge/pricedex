import SwiftUI

/// Cartes coréennes et chinoises : une ligne par langue, à ajouter au catalogue ou à retirer.
struct LanguagePacksView: View {
    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject var store: PriceDexStore

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    Text("Ces cartes ne sont téléchargées que si tu les ajoutes.")
                        .font(.app(.subheadline))
                        .foregroundStyle(Obsidian.textSecondary)
                    HairlineCard {
                        ForEach(store.languagePacks, id: \.language) { pack in
                            if pack.language != store.languagePacks.first?.language { Divider() }
                            row(pack)
                        }
                    }
                    Text("Cartes coréennes et taïwanaises : catalogue libre PTCG-database, licence MIT, © 2025 Weihang Ren.")
                        .font(.app(.footnote))
                        .foregroundStyle(Obsidian.textMuted)
                    if let error = store.languageError {
                        Text(verbatim: error)
                            .font(.app(.subheadline))
                            .foregroundStyle(Obsidian.danger)
                    }
                }
                .padding(16)
            }
            .background(Obsidian.background)
            .navigationTitle("Autres langues")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Fermer") { dismiss() } }
            }
        }
    }

    private func row(_ pack: FfiLanguagePack) -> some View {
        HStack(spacing: 12) {
            Text(verbatim: languageFlag(pack.language))
                .font(.system(size: 26))
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text(verbatim: name(pack))
                    .font(.app(.subheadline, .semibold))
                    .foregroundStyle(Obsidian.textPrimary)
                Text(verbatim: "\(cardsCountLabel(Int(pack.cards))), \(tr("\(Int(pack.sets)) extensions"))")
                    .font(.app(.caption))
                    .foregroundStyle(Obsidian.textSecondary)
                Text(verbatim: pack.prices != nil ? tr("Cotes Cardmarket, sans image") : tr("Pas encore de cote : le prix japonais sert de repère"))
                    .font(.app(.caption))
                    .foregroundStyle(Obsidian.textMuted)
            }
            Spacer(minLength: 8)
            if store.busyLanguage == pack.language {
                ProgressView()
            } else if pack.installed {
                Button("Retirer") { Task { await store.removeLanguage(pack) } }
                    .font(.app(.subheadline))
                    .foregroundStyle(Obsidian.textSecondary)
                    .frame(minHeight: 44)
                    .disabled(store.busyLanguage != nil)
                    .accessibilityLabel("Retirer : \(name(pack))")
            } else {
                Button { Task { await store.addLanguage(pack) } } label: {
                    Text("Ajouter")
                        .font(.app(.subheadline, .semibold))
                        .foregroundStyle(Obsidian.onAccent)
                        .padding(.horizontal, 14)
                        .frame(minHeight: 36)
                        .background(Obsidian.accent, in: Capsule())
                        .frame(minHeight: 44)
                }
                .buttonStyle(.plain)
                .disabled(store.busyLanguage != nil)
                .accessibilityLabel("Ajouter : \(name(pack))")
            }
        }
    }

    private func name(_ pack: FfiLanguagePack) -> String {
        switch pack.language {
        case "KR": tr("Cartes coréennes")
        case "TW": tr("Cartes de Taïwan (chinois traditionnel)")
        default: tr("Cartes de Chine (chinois simplifié)")
        }
    }
}
