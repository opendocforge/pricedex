import SwiftUI

/// Onglet Plus : toutes les fonctions, rangées par section, avec une recherche.
struct PlusView: View {
    @EnvironmentObject var store: PriceDexStore
    @EnvironmentObject var nav: AppNavigation
    @AppStorage(themeDarkKey) private var themeDark = false

    @State private var path: [AppRoute] = []
    @State private var query = ""
    @State private var stats: FfiCatalogStats?
    @State private var activeAlerts = 0

    private enum ToolSection: String, CaseIterable {
        case collection = "Ma collection"
        case market = "Marché"
        case account = "Compte"
    }

    private enum Kind {
        case route(AppRoute)
        case action(() -> Void)
        case currency
        case appearance
        case privacy
    }

    private struct Entry: Identifiable {
        let id: String
        let section: ToolSection
        let title: String
        let subtitle: String
        let keywords: String
        let symbol: String
        var tint: Color = Obsidian.accent
        let kind: Kind
    }

    private var entries: [Entry] {
        let date = store.priceFeedUpdatedAt.map { raw -> String in
            let parts = raw.prefix(10).split(separator: "-")
            return parts.count == 3 ? "\(parts[2])/\(parts[1])/\(parts[0])" : String(raw.prefix(10))
        } ?? "hors-ligne"
        let cards = Int(stats?.totalCards ?? 0)
        let sets = Int(stats?.totalSets ?? 0)
        return [
            Entry(id: "wishlist", section: .collection, title: "Wishlist", subtitle: "Les cartes que tu cherches",
                  keywords: "souhaits wishlist envies", symbol: "heart", tint: Obsidian.danger, kind: .route(.wishlist)),
            Entry(id: "duplicates", section: .collection, title: "Doublons", subtitle: "Cartes possédées en 2+ exemplaires",
                  keywords: "doublons duplicates double", symbol: "square.on.square", tint: Obsidian.sky, kind: .route(.duplicates)),
            Entry(id: "trade", section: .collection, title: "Mode Échange (P2P · QR)", subtitle: "Compare un échange en direct avec QR code",
                  keywords: "échange trade qr", symbol: "arrow.left.arrow.right", kind: .route(.trade)),
            Entry(id: "alerts", section: .market, title: "Alertes de prix",
                  subtitle: activeAlerts > 0 ? "\(activeAlerts) alerte\(activeAlerts > 1 ? "s" : "") active\(activeAlerts > 1 ? "s" : "")" : "Être prévenu quand une carte atteint ton seuil",
                  keywords: "alerte notification prix seuil", symbol: "bell.badge", kind: .route(.alerts)),
            Entry(id: "prices", section: .market,
                  title: store.isSyncingPrices ? "Actualisation des cotes…" : "Actualiser les cotes du marché",
                  subtitle: "Dernière mise à jour : \(date) · \(formatCount(cards)) cartes (\(sets) extensions)",
                  keywords: "cotes prix actualiser mise à jour refresh", symbol: "arrow.clockwise",
                  kind: .action({ Task { await store.syncPricesFromNetwork() } })),
            Entry(id: "currency", section: .market, title: "Devise d'affichage", subtitle: store.selectedCurrency,
                  keywords: "devise currency euro dollar yen", symbol: "eurosign", kind: .currency),
            Entry(id: "cloud", section: .account,
                  title: store.isCloudLoggedIn ? "Synchro cloud active" : "Sauvegarde cloud gratuite",
                  subtitle: store.cloudEmail ?? "Connecte un compte pour synchroniser tes appareils",
                  keywords: "synchronisation sync cloud compte connexion sauvegarde",
                  symbol: store.isCloudLoggedIn ? "checkmark.icloud" : "icloud",
                  tint: store.isCloudLoggedIn ? Obsidian.gain : Obsidian.textSecondary,
                  kind: .action({ nav.showCloudSheet = true })),
            Entry(id: "appearance", section: .account, title: "Apparence", subtitle: "",
                  keywords: "apparence thème sombre clair dark light mode", symbol: "circle.lefthalf.filled", kind: .appearance),
            Entry(id: "privacy", section: .account, title: "Mode discret", subtitle: "Masque la valeur sur l'app et le widget",
                  keywords: "discret masquer valeur privacy", symbol: "eye.slash", kind: .privacy),
            Entry(id: "tutorial", section: .account, title: "Revoir le tuto", subtitle: "Les écrans de prise en main",
                  keywords: "tuto tutoriel aide prise en main onboarding", symbol: "graduationcap",
                  kind: .action({ nav.showOnboarding = true })),
        ]
    }

    private static func normalize(_ text: String) -> String {
        text.folding(options: [.diacriticInsensitive, .caseInsensitive], locale: Locale(identifier: "fr_FR")).lowercased()
    }

    private var visibleEntries: [Entry] {
        let terms = Self.normalize(query).split(separator: " ").map(String.init)
        guard !terms.isEmpty else { return entries }
        return entries.filter { e in
            let hay = Self.normalize("\(e.title) \(e.subtitle) \(e.keywords)")
            return terms.allSatisfy { hay.contains($0) }
        }
    }

    var body: some View {
        let visible = visibleEntries
        NavigationStack(path: $path) {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    HStack(spacing: 8) {
                        Image(systemName: "magnifyingglass").foregroundStyle(Obsidian.textMuted)
                        TextField("Rechercher une fonction", text: $query)
                            .font(.subheadline)
                            .autocorrectionDisabled()
                        if !query.isEmpty {
                            Button { query = "" } label: {
                                Image(systemName: "xmark.circle.fill").foregroundStyle(Obsidian.textMuted)
                            }
                            .accessibilityLabel("Effacer")
                        }
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 10)
                    .background(Obsidian.surface)
                    .overlay(RoundedRectangle(cornerRadius: 12).stroke(Obsidian.border, lineWidth: 1))
                    .clipShape(RoundedRectangle(cornerRadius: 12))

                    if visible.isEmpty {
                        Text("Aucune fonction ne correspond à « \(query.trimmingCharacters(in: .whitespaces)) ».")
                            .font(.subheadline)
                            .foregroundStyle(Obsidian.textSecondary)
                    }

                    ForEach(ToolSection.allCases, id: \.self) { section in
                        let rows = visible.filter { $0.section == section }
                        if !rows.isEmpty {
                            VStack(alignment: .leading, spacing: 8) {
                                SectionLabel(text: section.rawValue)
                                VStack(spacing: 0) {
                                    ForEach(rows) { entry in
                                        row(entry)
                                        if entry.id != rows.last?.id {
                                            Divider().overlay(Obsidian.borderSubtle).padding(.leading, 52)
                                        }
                                    }
                                }
                                .background(Obsidian.surface)
                                .overlay(RoundedRectangle(cornerRadius: 14).stroke(Obsidian.border, lineWidth: 1))
                                .clipShape(RoundedRectangle(cornerRadius: 14))
                            }
                        }
                    }

                    Text("PriceDex v\(appVersion) · 100 % gratuit & hors-ligne · \(formatCount(stats?.hashedCards ?? 0)) empreintes visuelles")
                        .font(.caption2)
                        .foregroundStyle(Obsidian.textMuted)
                        .frame(maxWidth: .infinity)
                        .padding(.top, 4)
                }
                .padding(16)
            }
            .background(Obsidian.background)
            .navigationTitle("Plus")
            .navigationDestination(for: AppRoute.self) { RouteDestination(route: $0) }
            .onAppear {
                stats = try? store.engine.getCatalogStats()
                activeAlerts = ((try? store.engine.listPriceAlerts()) ?? []).filter { !$0.triggered }.count
                consumeJump()
            }
            .onChange(of: nav.plusJump) { _, _ in consumeJump() }
        }
    }

    private var appVersion: String {
        Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "?"
    }

    private func consumeJump() {
        guard let route = nav.plusJump else { return }
        nav.plusJump = nil
        path = [route]
    }

    @ViewBuilder
    private func row(_ entry: Entry) -> some View {
        switch entry.kind {
        case .route(let route):
            NavigationLink(value: route) { rowLabel(entry, chevron: true) }
                .buttonStyle(.plain)
        case .action(let action):
            Button(action: action) { rowLabel(entry, chevron: false) }
                .buttonStyle(.plain)
        case .currency:
            VStack(alignment: .leading, spacing: 8) {
                rowLabel(entry, chevron: false)
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 6) {
                        ForEach(["EUR", "USD", "CHF", "GBP", "JPY", "CAD"], id: \.self) { cur in
                            FilterChip(label: cur, active: store.selectedCurrency == cur) { store.setCurrency(cur) }
                        }
                    }
                    .padding(.leading, 52)
                    .padding(.trailing, 14)
                }
                .padding(.bottom, 12)
            }
        case .appearance:
            HStack {
                rowLabel(entry, chevron: false)
                Picker("Apparence", selection: $themeDark) {
                    Text("Clair").tag(false)
                    Text("Sombre").tag(true)
                }
                .pickerStyle(.segmented)
                .frame(width: 150)
                .padding(.trailing, 14)
            }
        case .privacy:
            Toggle(isOn: Binding(get: { store.privacyMode }, set: { _ in store.togglePrivacy() })) {
                rowLabel(entry, chevron: false)
            }
            .tint(Obsidian.accent)
            .padding(.trailing, 14)
        }
    }

    private func rowLabel(_ entry: Entry, chevron: Bool) -> some View {
        HStack(spacing: 12) {
            Image(systemName: entry.symbol)
                .font(.system(size: 16, weight: .semibold))
                .foregroundStyle(entry.tint)
                .frame(width: 26)
            VStack(alignment: .leading, spacing: 2) {
                Text(entry.title)
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(Obsidian.textPrimary)
                if !entry.subtitle.isEmpty {
                    Text(entry.subtitle)
                        .font(.caption)
                        .foregroundStyle(Obsidian.textMuted)
                        .lineLimit(2)
                }
            }
            Spacer(minLength: 0)
            if chevron {
                Image(systemName: "chevron.right")
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(Obsidian.textMuted)
            }
        }
        .padding(.leading, 14)
        .padding(.trailing, chevron ? 14 : 0)
        .padding(.vertical, 12)
        .contentShape(Rectangle())
    }
}

// MARK: - Salon d'échange

struct TradeRoomView: View {
    @EnvironmentObject var store: PriceDexStore

    var body: some View {
        let mine = store.trade.myTotalCents
        let partner = store.trade.partnerTotalCents
        let delta = partner - mine

        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                HStack {
                    SectionLabel(text: "Salon")
                    Spacer()
                    StatusPill(text: store.trade.roomCode, color: Obsidian.textPrimary)
                }

                HairlineCard {
                    HStack(alignment: .top) {
                        VStack(alignment: .leading, spacing: 12) {
                            TradeSide(label: "Mon côté", cents: mine)
                            TradeSide(label: "Partenaire", cents: partner)
                        }
                        Spacer()
                        if let qr = store.tradeQrUri {
                            QrCodeImageView(content: qr, size: 104)
                                .padding(6)
                                .background(Color.white)
                                .clipShape(RoundedRectangle(cornerRadius: 10))
                        }
                    }
                    Divider().overlay(Obsidian.border)
                    HStack {
                        Image(systemName: delta >= 0 ? "checkmark.circle.fill" : "exclamationmark.triangle.fill")
                            .foregroundStyle(delta >= 0 ? Obsidian.gain : Obsidian.danger)
                        Text(store.trade.verdict)
                            .font(.subheadline.weight(.medium))
                            .foregroundStyle(Obsidian.textPrimary)
                    }
                    if mine > 0 || partner > 0 {
                        Button {
                            store.completeCurrentTrade()
                        } label: {
                            Label("Finaliser & transférer", systemImage: "checkmark.seal.fill")
                                .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(PrimaryButtonStyle())
                    }
                }

                HStack(spacing: 10) {
                    Button {
                        store.addTradeItem(side: "mine", catalogId: "pkmn-sv03.5-199", name: "Dracaufeu ex", cents: 19800)
                    } label: { Label("Ma carte", systemImage: "plus").frame(maxWidth: .infinity) }
                    .buttonStyle(PrimaryButtonStyle())

                    Button {
                        store.addTradeItem(side: "partner", catalogId: "sealed-sv3pt5-etb-fr", name: "ETB 151 FR", cents: 13200)
                    } label: { Label("Partenaire", systemImage: "plus").frame(maxWidth: .infinity) }
                    .buttonStyle(GhostButtonStyle())
                }

                if !store.tradeHistory.isEmpty {
                    SectionLabel(text: "Journal des échanges")
                    ForEach(store.tradeHistory.prefix(5), id: \.id) { rec in
                        HairlineCard(padding: 12) {
                            HStack {
                                Text(rec.roomCode).font(.caption.bold()).foregroundStyle(Obsidian.textPrimary)
                                Spacer()
                                Text("\(formatEuro(rec.myTotalCents)) ⇄ \(formatEuro(rec.partnerTotalCents))")
                                    .font(.caption).foregroundStyle(Obsidian.textSecondary)
                            }
                            Text("Reçu : \(rec.partnerSummary)")
                                .font(.caption).foregroundStyle(Obsidian.textSecondary).lineLimit(1)
                        }
                    }
                }
            }
            .padding(16)
        }
        .background(Obsidian.background)
        .navigationTitle("Échange")
        .navigationBarTitleDisplayMode(.inline)
    }
}

private struct TradeSide: View {
    let label: String
    let cents: Int64
    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(label).font(.caption).foregroundStyle(Obsidian.textMuted)
            Text(formatEuro(cents))
                .font(.system(size: 22, weight: .semibold, design: .rounded)).monospacedDigit()
                .foregroundStyle(Obsidian.textPrimary)
        }
    }
}
