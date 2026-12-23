import SwiftUI

/// Où aller à la fin de la prise en main.
enum OnboardingExit { case home, scanner, search }

/// Prise en main en quatre étapes : ce que l'utilisateur fait de ses cartes, leur langue,
/// puis les deux façons d'ajouter une première carte (scanner ou recherche). Montrée une
/// fois ; « Plus tard » la passe, et « Revoir le tuto » dans Plus la remontre.
struct OnboardingView: View {
    let onFinish: (OnboardingExit) -> Void

    @State private var step = 0
    @State private var language = UserDefaults.standard.string(forKey: PrefKeys.cardLanguage) ?? "FR"
    @State private var goals = loadCardGoals()

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                StepDots(current: step, total: 4)
                Spacer()
                Button("Plus tard") { finish(.home) }
                    .foregroundStyle(Obsidian.textSecondary)
            }

            Spacer(minLength: 16)

            Group {
                switch step {
                case 0:
                    OnboardingStep(symbol: "sparkles", title: "Tu fais quoi de tes cartes ?",
                                   bodyText: "Choisis-en autant que tu veux : l'accueil s'adapte.") {
                        LazyVGrid(columns: [GridItem(.flexible(), spacing: 10), GridItem(.flexible(), spacing: 10)], spacing: 10) {
                            ForEach(CardGoal.allCases) { goal in
                                GoalOption(goal: goal, selected: goals.contains(goal)) {
                                    if goals.contains(goal) { goals.remove(goal) } else { goals.insert(goal) }
                                }
                            }
                        }
                    }
                case 1:
                    OnboardingStep(symbol: "character.bubble", title: "Tes cartes sont en quelle langue ?",
                                   bodyText: "Choisis la langue proposée par défaut quand tu ajoutes une carte. Tu pourras la changer à chaque ajout, et le scanner lit celle qui est imprimée sur la carte.") {
                        LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 8), count: 4), spacing: 10) {
                            ForEach(cardLanguages, id: \.self) { code in
                                FilterChip(label: "\(languageFlag(code)) \(code)", active: language == code) { language = code }
                            }
                        }
                    }
                case 2:
                    OnboardingStep(symbol: "viewfinder", title: "Scanne une carte",
                                   bodyText: "Pose la carte à plat, bien éclairée : le scanner la repère, prend la photo tout seul et la retrouve, même hors ligne. Scanne autant que tu veux : tes photos restent sur ton téléphone.") {
                        EmptyView()
                    }
                default:
                    OnboardingStep(symbol: "magnifyingglass", title: "Ou cherche-la",
                                   bodyText: "Tape un nom (Dracaufeu, Charizard, リザードン), un numéro comme 199/165 ou un coffret. Ajoute-la avec son état et ton prix d'achat pour suivre ta plus-value.") {
                        EmptyView()
                    }
                }
            }
            .frame(maxWidth: .infinity)

            Spacer(minLength: 16)

            VStack(spacing: 10) {
                switch step {
                case 0, 1:
                    Button { step += 1 } label: { Text("Continuer").frame(maxWidth: .infinity) }
                        .buttonStyle(PrimaryButtonStyle())
                case 2:
                    Button { finish(.scanner) } label: { Text("Ouvrir le scanner").frame(maxWidth: .infinity) }
                        .buttonStyle(PrimaryButtonStyle())
                    Button { step = 3 } label: { Text("Je n'ai pas de carte sous la main").frame(maxWidth: .infinity) }
                        .buttonStyle(GhostButtonStyle())
                default:
                    Button { finish(.search) } label: { Text("Chercher ma première carte").frame(maxWidth: .infinity) }
                        .buttonStyle(PrimaryButtonStyle())
                    Button { finish(.home) } label: { Text("Explorer l'app").frame(maxWidth: .infinity) }
                        .buttonStyle(GhostButtonStyle())
                }
            }
        }
        .padding(24)
        .background(Obsidian.background.ignoresSafeArea())
    }

    private func finish(_ exit: OnboardingExit) {
        let defaults = UserDefaults.standard
        defaults.set(language, forKey: PrefKeys.cardLanguage)
        saveCardGoals(goals)
        defaults.set(true, forKey: PrefKeys.onboardingDone)
        onFinish(exit)
    }
}

private struct OnboardingStep<Extra: View>: View {
    let symbol: String
    let title: String
    let bodyText: String
    @ViewBuilder let extra: () -> Extra

    var body: some View {
        VStack(spacing: 16) {
            Image(systemName: symbol)
                .font(.system(size: 40, weight: .semibold))
                .foregroundStyle(Obsidian.accent)
                .frame(width: 88, height: 88)
                .background(Obsidian.accentTint)
                .clipShape(RoundedRectangle(cornerRadius: 24))
            uiText(title)
                .font(.app(.title2, .bold))
                .foregroundStyle(Obsidian.textPrimary)
                .multilineTextAlignment(.center)
            Text(bodyText)
                .font(.app(.body))
                .foregroundStyle(Obsidian.textSecondary)
                .multilineTextAlignment(.center)
            extra()
        }
    }
}

private struct StepDots: View {
    let current: Int
    let total: Int

    var body: some View {
        HStack(spacing: 6) {
            ForEach(0..<total, id: \.self) { i in
                RoundedRectangle(cornerRadius: 4)
                    .fill(i == current ? Obsidian.accent : Obsidian.borderSubtle)
                    .frame(width: i == current ? 22 : 8, height: 8)
            }
        }
        .accessibilityElement()
        .accessibilityLabel("Étape \(current + 1) sur \(total)")
    }
}

private struct GoalOption: View {
    let goal: CardGoal
    let selected: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            VStack(alignment: .leading, spacing: 4) {
                Image(systemName: goal.symbol)
                    .font(.system(size: 20, weight: .semibold))
                    .foregroundStyle(selected ? Obsidian.accent : Obsidian.textSecondary)
                Text(goal.label)
                    .font(.app(.subheadline, .semibold))
                    .foregroundStyle(Obsidian.textPrimary)
                Text(goal.hint)
                    .font(.app(.caption))
                    .foregroundStyle(Obsidian.textSecondary)
                    .lineLimit(2, reservesSpace: true)
                    .multilineTextAlignment(.leading)
            }
            // Quatre tuiles de même hauteur, quelle que soit la longueur des textes.
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            .padding(12)
            .background(selected ? Obsidian.accentTint : Obsidian.surface)
            .overlay(
                RoundedRectangle(cornerRadius: 14)
                    .stroke(selected ? Obsidian.accent : Obsidian.border, lineWidth: selected ? 2 : 1)
            )
            .clipShape(RoundedRectangle(cornerRadius: 14))
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}
