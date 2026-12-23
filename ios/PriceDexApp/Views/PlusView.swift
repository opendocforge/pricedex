import SwiftUI

/// Onglet Plus : toutes les fonctions, rangées par section, avec une recherche.
struct PlusView: View {
    @EnvironmentObject var store: PriceDexStore
    @EnvironmentObject var nav: AppNavigation
    @AppStorage(RevealStyle.storageKey) private var revealStyleRaw = RevealStyle.holo.rawValue

    @State private var path: [AppRoute] = []
    @State private var query = ""
    @State private var stats: FfiCatalogStats?
    @State private var activeAlerts = 0
    @State private var accuracy: FfiPriceAccuracy?
    @State private var csvFile: URL?
    @State private var csvError: String?

    private enum ToolSection: String, CaseIterable {
        case style = "Style de l'app"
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
        case reveal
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
        } ?? tr("hors-ligne")
        let cards = Int(stats?.totalCards ?? 0)
        let sets = Int(stats?.totalSets ?? 0)
        let all: [Entry?] = [
            // En tête : sinon personne ne le trouve.
            Entry(id: "appearance", section: .style, title: "Apparence", subtitle: "",
                  keywords: "apparence style thème sombre clair dark light mode bourse vitrine classeur", symbol: "circle.lefthalf.filled", kind: .appearance),
            Entry(id: "species", section: .collection, title: "Index des espèces", subtitle: "Toutes les espèces, cochées d'après ta collection",
                  keywords: "pokedex espèces pokémon numéro national", symbol: "pawprint", kind: .route(.species)),
            Entry(id: "wishlist", section: .collection, title: "Wishlist", subtitle: "Les cartes que tu cherches",
                  keywords: "souhaits wishlist envies", symbol: "heart", tint: Obsidian.danger, kind: .route(.wishlist)),
            Entry(id: "duplicates", section: .collection, title: "Doublons", subtitle: "Cartes possédées en 2+ exemplaires",
                  keywords: "doublons duplicates double", symbol: "square.on.square", tint: Obsidian.sky, kind: .route(.duplicates)),
            Entry(id: "import", section: .collection, title: "Importer une collection",
                  subtitle: "Depuis une autre application ou un tableur",
                  keywords: "import importer csv excel numbers tableur fichier pokécardex pokéitem collectr tcgplayer", symbol: "square.and.arrow.down",
                  kind: .action({ nav.showImportSheet = true })),
            Entry(id: "csv", section: .collection, title: "Exporter ma collection (CSV)",
                  subtitle: "Un tableau à ouvrir dans Numbers, Excel ou une autre app",
                  keywords: "export csv tableau sauvegarde excel numbers fichier", symbol: "square.and.arrow.up",
                  kind: .action({ exportCsv() })),
            Entry(id: "trade", section: .collection, title: "Mode Échange (P2P · QR)", subtitle: "Compare un échange en direct avec QR code",
                  keywords: "échange trade qr", symbol: "arrow.left.arrow.right", kind: .route(.trade)),
            Entry(id: "alerts", section: .market, title: "Alertes de prix",
                  subtitle: activeAlerts > 1 ? tr("\(activeAlerts) alertes actives") : activeAlerts == 1 ? tr("1 alerte active") : "Être prévenu quand une carte atteint ton seuil",
                  keywords: "alerte notification prix seuil", symbol: "bell.badge", kind: .route(.alerts)),
            Entry(id: "prices", section: .market,
                  title: store.isSyncingPrices ? "Actualisation des cotes…" : "Actualiser les cotes du marché",
                  subtitle: tr("Dernière mise à jour : \(date), \(formatCount(cards)) cartes, \(sets) extensions"),
                  keywords: "cotes prix actualiser mise à jour refresh", symbol: "arrow.clockwise",
                  kind: .action({ Task { await store.syncPricesFromNetwork() } })),
            accuracy.map {
                Entry(id: "accuracy", section: .market, title: "Précision des prix",
                      subtitle: tr("À \(formatPercent($0.medianPercent)) près, une fois sur deux"),
                      keywords: "précision fiabilité confiance écart cotes accuracy reliable", symbol: "checkmark.seal", kind: .route(.accuracy))
            },
            Entry(id: "currency", section: .market, title: "Devise d'affichage", subtitle: store.selectedCurrency,
                  keywords: "devise currency euro dollar yen", symbol: "eurosign", kind: .currency),
            Entry(id: "cloud", section: .account,
                  title: store.isCloudLoggedIn ? "Synchro cloud active" : "Sauvegarde cloud gratuite",
                  subtitle: store.cloudEmail ?? "Connecte un compte pour synchroniser tes appareils",
                  keywords: "synchronisation sync cloud compte connexion sauvegarde",
                  symbol: store.isCloudLoggedIn ? "checkmark.icloud" : "icloud",
                  tint: store.isCloudLoggedIn ? Obsidian.gain : Obsidian.textSecondary,
                  kind: .action({ nav.showCloudSheet = true })),
            Entry(id: "reveal", section: .account, title: "Animation du scanner",
                  subtitle: (RevealStyle(rawValue: revealStyleRaw) ?? .holo).summary,
                  keywords: "animation scanner holo éclat révélation effet carte trouvée", symbol: "sparkles", kind: .reveal),
            Entry(id: "privacy", section: .account, title: "Mode discret", subtitle: "Masque la valeur sur l'app et le widget",
                  keywords: "discret masquer valeur privacy", symbol: "eye.slash", kind: .privacy),
            Entry(id: "tutorial", section: .account, title: "Revoir le tuto", subtitle: "Les écrans de prise en main",
                  keywords: "tuto tutoriel aide prise en main onboarding", symbol: "graduationcap",
                  kind: .action({ nav.showOnboarding = true })),
        ]
        return all.compactMap { $0 }
    }

    private static func normalize(_ text: String) -> String {
        text.folding(options: [.diacriticInsensitive, .caseInsensitive], locale: Locale(identifier: "fr_FR")).lowercased()
    }

    private var visibleEntries: [Entry] {
        let terms = Self.normalize(query).split(separator: " ").map(String.init)
        guard !terms.isEmpty else { return entries }
        return entries.filter { e in
            // Titre tel qu'il est affiché (traduit) en plus du français.
            let shown = tr(String.LocalizationValue(e.title))
            let hay = Self.normalize("\(shown) \(e.title) \(e.subtitle) \(e.keywords)")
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
                            .font(.app(.subheadline))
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
                            .font(.app(.subheadline))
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

                    Text("Pépite v\(appVersion) · gratuit & hors-ligne · \(formatCount(stats?.hashedCards ?? 0)) empreintes visuelles")
                        .font(.app(.caption2))
                        .foregroundStyle(Obsidian.textMuted)
                        .frame(maxWidth: .infinity)
                        .padding(.top, 4)
                    Text("Pépite est une application indépendante, ni affiliée ni approuvée par Nintendo, Creatures, GAME FREAK ou The Pokémon Company. Les noms et images des cartes appartiennent à leurs détenteurs.")
                        .font(.app(.caption2))
                        .foregroundStyle(Obsidian.textMuted)
                        .multilineTextAlignment(.center)
                        .frame(maxWidth: .infinity)
                }
                .padding(16)
            }
            .background(Obsidian.background)
            .navigationTitle("Plus")
            .navigationDestination(for: AppRoute.self) { RouteDestination(route: $0) }
            .onAppear {
                stats = try? store.engine.getCatalogStats()
                accuracy = store.engine.priceAccuracy()
                activeAlerts = ((try? store.engine.listPriceAlerts()) ?? []).filter { !$0.triggered }.count
                consumeJump()
            }
            .onChange(of: nav.plusJump) { _, _ in consumeJump() }
            .sheet(isPresented: Binding(get: { csvFile != nil }, set: { if !$0 { csvFile = nil } })) {
                if let csvFile { ShareFileSheet(url: csvFile) }
            }
            .alert("Export impossible", isPresented: Binding(get: { csvError != nil }, set: { if !$0 { csvError = nil } })) {
                Button("OK", role: .cancel) {}
            } message: {
                Text(csvError ?? "")
            }
        }
    }

    /// Export CSV de la collection (même format que sur Android, réimportable), partagé par la
    /// feuille système : Fichiers, Mail, AirDrop…
    private func exportCsv() {
        do {
            let csv = try store.engine.exportCsv()
            let file = FileManager.default.temporaryDirectory.appendingPathComponent("pepite-collection.csv")
            try csv.write(to: file, atomically: true, encoding: .utf8)
            csvFile = file
        } catch {
            csvError = PriceDexStore.describe(error)
        }
    }

    /// « 0.14.0 (1632950) » : le nombre entre parenthèses change à chaque construction, pas la version.
    private var appVersion: String {
        let info = Bundle.main.infoDictionary
        let version = info?["CFBundleShortVersionString"] as? String ?? "?"
        return "\(version) (\(info?["CFBundleVersion"] as? String ?? "?"))"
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
            AppearancePicker().padding(14)
        case .reveal:
            HStack {
                rowLabel(entry, chevron: false)
                Picker("Animation du scanner", selection: $revealStyleRaw) {
                    ForEach(RevealStyle.allCases) { style in
                        Text(style.label).tag(style.rawValue)
                    }
                }
                .pickerStyle(.menu)
                .tint(Obsidian.textPrimary)
                .padding(.trailing, 6)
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
                uiText(entry.title)
                    .font(.app(.subheadline, .semibold))
                    .foregroundStyle(Obsidian.textPrimary)
                if !entry.subtitle.isEmpty {
                    uiText(entry.subtitle)
                        .font(.app(.caption))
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
    @State private var pickerSide: String?

    var body: some View {
        let mine = store.tradeItems.filter { $0.side == "mine" }
        let theirs = store.tradeItems.filter { $0.side != "mine" }
        let currency = store.trade.currency

        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                HStack {
                    SectionLabel(text: "Salon")
                    Spacer()
                    StatusPill(text: store.trade.roomCode, color: Obsidian.textPrimary)
                }

                TradeBalanceCard(balance: store.trade, hasMine: !mine.isEmpty, hasTheirs: !theirs.isEmpty)

                // La table : ce que je donne à gauche, ce que je reçois à droite.
                HStack(alignment: .top, spacing: 10) {
                    TradeColumn(title: "Je donne", items: mine, currency: currency, accent: Obsidian.accent,
                                onAdd: { pickerSide = "mine" }, onRemove: { store.removeTradeItem($0) })
                    TradeColumn(title: "Je reçois", items: theirs, currency: currency, accent: Obsidian.sky,
                                onAdd: { pickerSide = "partner" }, onRemove: { store.removeTradeItem($0) })
                }

                if let qr = store.tradeQrUri {
                    HairlineCard {
                        HStack(spacing: 14) {
                            QrCodeImageView(content: qr, size: 104)
                                .padding(6)
                                .background(Color.white)
                                .clipShape(RoundedRectangle(cornerRadius: 10))
                            VStack(alignment: .leading, spacing: 4) {
                                Text("Montre ce QR à ton partenaire")
                                    .font(.app(.subheadline, .semibold))
                                    .foregroundStyle(Obsidian.textPrimary)
                                Text("Il le scanne avec Pépite et voit la même table, côtés inversés.")
                                    .font(.app(.caption))
                                    .foregroundStyle(Obsidian.textSecondary)
                            }
                        }
                    }
                }

                if !store.tradeItems.isEmpty {
                    Button {
                        store.completeCurrentTrade()
                    } label: {
                        Label("Valider l'échange", systemImage: "checkmark.seal.fill")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(PrimaryButtonStyle())
                    Button {
                        store.resetTrade()
                    } label: {
                        Text("Vider la table").frame(maxWidth: .infinity)
                    }
                    .buttonStyle(GhostButtonStyle())
                }

                if !store.tradeHistory.isEmpty {
                    SectionLabel(text: "Journal des échanges")
                    ForEach(store.tradeHistory.prefix(5), id: \.id) { rec in
                        HairlineCard(padding: 12) {
                            HStack {
                                Text(rec.roomCode).font(.app(.caption, .bold)).foregroundStyle(Obsidian.textPrimary)
                                Spacer()
                                Text("\(formatMoney(rec.myTotalCents, currency: rec.currency)) ⇄ \(formatMoney(rec.partnerTotalCents, currency: rec.currency))")
                                    .font(.app(.caption)).foregroundStyle(Obsidian.textSecondary)
                            }
                            Text("Reçu : \(rec.partnerSummary)")
                                .font(.app(.caption)).foregroundStyle(Obsidian.textSecondary).lineLimit(1)
                        }
                    }
                }
            }
            .padding(16)
        }
        .background(Obsidian.background)
        .navigationTitle("Échange")
        .navigationBarTitleDisplayMode(.inline)
        .sheet(item: Binding(
            get: { pickerSide.map { TradePickerSide(side: $0) } },
            set: { pickerSide = $0?.side }
        )) { target in
            TradeCardPicker(side: target.side) { card in
                store.addTradeItem(side: target.side, card: card)
                pickerSide = nil
            }
            .environmentObject(store)
        }
    }
}

private struct TradePickerSide: Identifiable {
    let side: String
    var id: String { side }
}

/// Les deux totaux face à face, une barre qui penche du côté le plus lourd et le verdict en clair.
private struct TradeBalanceCard: View {
    let balance: FfiTradeBalance
    let hasMine: Bool
    let hasTheirs: Bool

    var body: some View {
        let give = balance.myTotalCents
        let receive = balance.partnerTotalCents
        let total = max(1, give + receive)
        let giveShare = give + receive == 0 ? 0.5 : Double(give) / Double(total)
        let delta = balance.deltaForMeCents
        let balanced = balance.imbalancePercent <= 5
        let verdict: (String, Color) = {
            if !hasMine || !hasTheirs { return (tr("Pose des cartes des deux côtés pour comparer."), Obsidian.textMuted) }
            if balanced { return (tr("Échange équilibré"), Obsidian.gain) }
            if delta > 0 { return (tr("Tu gagnes \(formatMoney(abs(delta), currency: balance.currency))"), Obsidian.gain) }
            return (tr("Tu donnes \(formatMoney(abs(delta), currency: balance.currency)) de plus"), Obsidian.danger)
        }()
        HairlineCard {
            HStack {
                TradeAmount(label: "Je donne", cents: give, currency: balance.currency, accent: Obsidian.accent, alignment: .leading)
                Spacer()
                Image(systemName: "arrow.left.arrow.right")
                    .font(.system(size: 15, weight: .semibold))
                    .foregroundStyle(Obsidian.textPrimary)
                    .frame(width: 38, height: 38)
                    .background(Circle().fill(Obsidian.surfaceElevated))
                Spacer()
                TradeAmount(label: "Je reçois", cents: receive, currency: balance.currency, accent: Obsidian.sky, alignment: .trailing)
            }
            GeometryReader { geo in
                HStack(spacing: 3) {
                    Capsule().fill(Obsidian.accent)
                        .frame(width: max(4, (geo.size.width - 3) * CGFloat(giveShare)))
                    Capsule().fill(Obsidian.sky)
                }
                .animation(.easeOut(duration: 0.5), value: giveShare)
            }
            .frame(height: 8)
            Text(verdict.0)
                .font(.app(.subheadline, .semibold))
                .foregroundStyle(verdict.1)
        }
    }
}

private struct TradeAmount: View {
    let label: String
    let cents: Int64
    let currency: String
    let accent: Color
    let alignment: HorizontalAlignment

    var body: some View {
        VStack(alignment: alignment, spacing: 2) {
            HStack(spacing: 5) {
                Circle().fill(accent).frame(width: 8, height: 8)
                Text(label.uppercased())
                    .font(.app(size: 11, .semibold))
                    .tracking(1)
                    .foregroundStyle(Obsidian.textMuted)
            }
            Text(formatMoney(cents, currency: currency))
                .font(.app(size: 22, .bold)).monospacedDigit()
                .foregroundStyle(Obsidian.textPrimary)
                .lineLimit(1)
                .minimumScaleFactor(0.6)
        }
    }
}

/// Un côté de la table : ses cartes (image, nom, valeur, retrait) et une tuile « Ajouter ».
private struct TradeColumn: View {
    let title: String
    let items: [FfiTradeItem]
    let currency: String
    let accent: Color
    let onAdd: () -> Void
    let onRemove: (String) -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 6) {
                Circle().fill(accent).frame(width: 8, height: 8)
                uiText(title).font(.app(.subheadline, .bold)).foregroundStyle(Obsidian.textPrimary)
                if !items.isEmpty {
                    Text("\(items.reduce(0) { $0 + Int($1.quantity) })")
                        .font(.app(.caption)).foregroundStyle(Obsidian.textMuted)
                }
            }
            ForEach(items, id: \.itemId) { item in
                HStack(spacing: 8) {
                    CardArtwork(url: item.imageUrl, name: item.displayName, cornerRadius: 4)
                        .frame(width: 34)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(item.displayName)
                            .font(.app(.caption, .semibold))
                            .foregroundStyle(Obsidian.textPrimary)
                            .lineLimit(2)
                        Text(item.unitValueCents > 0
                             ? formatMoney(item.unitValueCents * Int64(item.quantity), currency: currency)
                             : "Sans cote")
                            .font(.app(.caption2)).monospacedDigit()
                            .foregroundStyle(item.unitValueCents > 0 ? Obsidian.textSecondary : Obsidian.danger)
                    }
                    Spacer(minLength: 0)
                    Button { onRemove(item.itemId) } label: {
                        Image(systemName: "xmark")
                            .font(.system(size: 11, weight: .bold))
                            .foregroundStyle(Obsidian.textMuted)
                            .frame(width: 26, height: 26)
                    }
                    .accessibilityLabel("Retirer")
                }
                .padding(6)
                .background(Obsidian.surface)
                .overlay(RoundedRectangle(cornerRadius: 12).stroke(accent.opacity(0.35), lineWidth: 1))
                .clipShape(RoundedRectangle(cornerRadius: 12))
            }
            Button(action: onAdd) {
                HStack(spacing: 6) {
                    Image(systemName: "plus")
                    Text("Ajouter")
                }
                .font(.app(.caption, .semibold))
                .foregroundStyle(accent)
                .frame(maxWidth: .infinity)
                .padding(.vertical, 14)
                .overlay(RoundedRectangle(cornerRadius: 12).stroke(accent.opacity(0.5), style: StrokeStyle(lineWidth: 1, dash: [5, 4])))
            }
        }
        .frame(maxWidth: .infinity, alignment: .top)
    }
}

/// Choix d'une carte à poser : ma collection (les plus chères d'abord) ou tout le catalogue.
private struct TradeCardPicker: View {
    @EnvironmentObject var store: PriceDexStore
    @Environment(\.dismiss) private var dismiss
    let side: String
    let onPick: (FfiCard) -> Void
    @State private var query = ""
    @State private var results: [FfiCard] = []

    private var ownedSorted: [FfiCard] {
        store.ownedCardIndex.values.sorted { ($0.marketPriceEurCents ?? 0) > ($1.marketPriceEurCents ?? 0) }
    }

    var body: some View {
        NavigationStack {
            List {
                let shown = query.trimmingCharacters(in: .whitespaces).isEmpty
                    ? (side == "mine" ? ownedSorted : store.cards)
                    : results
                ForEach(shown, id: \.id) { card in
                    Button { onPick(card) } label: {
                        HStack(spacing: 12) {
                            CardArtwork(url: card.imageUrl, name: card.name, cornerRadius: 5)
                                .frame(width: 38)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(card.name).font(.app(.subheadline, .semibold)).foregroundStyle(Obsidian.textPrimary)
                                Text(verbatim: numberTag(card.number) ?? "").font(.app(.caption)).foregroundStyle(Obsidian.textMuted)
                            }
                            Spacer()
                            Text(card.marketPriceEurCents.map { formatEuro($0) } ?? tr("Sans cote"))
                                .font(.app(.subheadline, .semibold)).monospacedDigit()
                                .foregroundStyle(card.marketPriceEurCents == nil ? Obsidian.danger : Obsidian.textPrimary)
                            Image(systemName: "plus.circle.fill").foregroundStyle(Obsidian.accent)
                        }
                    }
                }
            }
            .listStyle(.plain)
            .searchable(text: $query, prompt: side == "mine" ? Text("Une carte de ma collection") : Text("Une carte du catalogue"))
            .onChange(of: query) { _, newValue in
                let q = newValue.trimmingCharacters(in: .whitespaces)
                results = q.isEmpty ? [] : ((try? store.engine.searchCardsByGame(query: q, game: nil, limit: 60)) ?? [])
            }
            .navigationTitle(side == "mine" ? "Je donne" : "Je reçois")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Fermer") { dismiss() }
                }
            }
        }
    }
}
