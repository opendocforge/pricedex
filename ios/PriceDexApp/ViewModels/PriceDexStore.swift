import Foundation
import SwiftUI
import WidgetKit

/// User-Agent des appels réseau : suit MARKETING_VERSION (ios/project.yml).
private let pricedexUserAgent =
    "Pepite-iOS/\(Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "?")"

/// Le moteur Rust protège lui-même sa base (verrou interne) : on peut l'appeler hors du fil principal.
private struct EngineBox: @unchecked Sendable {
    let engine: PriceDexEngine
}

@MainActor
final class PriceDexStore: ObservableObject {
    /// Un seul moteur (donc une seule base ouverte) pour l'app et l'actualisation en arrière-plan.
    static let shared = PriceDexStore()

    let engine: PriceDexEngine

    static let defaultPriceFeedURL = URL(
        string: "https://raw.githubusercontent.com/opendocforge/pricedex/price-feed/prices.json"
    )!
    static let defaultApiBaseURL = "https://pricedex-api-1iqs.onrender.com"

    @Published var portfolio: FfiPortfolioSummary
    @Published var sets: [FfiCardSet] = []
    @Published var alerts: [FfiTriggeredAlert] = []
    @Published var searchQuery: String = ""
    @Published var selectedGame: String? = nil
    @Published var selectedCurrency: String
    @Published var privacyMode: Bool
    @Published var cards: [FfiCard] = []
    @Published var trade: FfiTradeBalance
    @Published var tradeQrUri: String?
    @Published var tradeHistory: [FfiTradeRecord] = []
    @Published var analytics: FfiPortfolioAnalytics?
    @Published var priceFeedUpdatedAt: String?
    @Published var isSyncingPrices: Bool = false
    /// La dernière actualisation des cotes n'a pas abouti (hors ligne).
    @Published var priceSyncFailed: Bool = false
    /// Raison du dernier ajout rapide qui a échoué ; affichée dans une alerte par `ContentView`.
    @Published var addCardError: String?
    /// Fiches des cartes et coffrets possédés, pour les visuels de la galerie d'accueil.
    @Published var ownedCardIndex: [String: FfiCard] = [:]
    @Published var sealedIndex: [String: FfiSealedProduct] = [:]
    /// Objets de la collection prêts à afficher, avec leur variation sur 7 jours.
    @Published private(set) var ownedItems: [OwnedItem] = []
    /// Un classeur par extension commencée, le plus avancé d'abord.
    @Published private(set) var binders: [SetBinder] = []
    /// Augmente à chaque relecture de la collection : les écrans rechargent ce qui en dépend.
    @Published private(set) var revision = 0
    /// Cartes posées sur la table d'échange, des deux côtés.
    @Published var tradeItems: [FfiTradeItem] = []
    /// Vrai pendant l'installation du catalogue embarqué (premier lancement, nouveau catalogue).
    @Published var isInstallingCatalog: Bool = false
    /// Langues dont les cartes s'ajoutent à la demande ; vide tant que le sommaire n'est pas lu.
    @Published private(set) var languagePacks: [FfiLanguagePack] = []
    /// Langue en cours d'ajout ou de retrait.
    @Published private(set) var busyLanguage: String?
    @Published private(set) var languageError: String?
    /// Échec de l'installation du catalogue, affiché avec « Réessayer ».
    @Published var catalogError: String?

    /// À changer à chaque nouveau catalogue embarqué, comme CATALOG_MARKER sur Android.
    static let catalogMarker = "pricedex_catalog_v0111_dhash_merged"

    // Cloud sync (Render API)
    @Published var cloudServerUrl: String
    @Published var cloudEmail: String?
    @Published var cloudToken: String?
    @Published var cloudLastSync: String?
    @Published var cloudStatusMessage: String?
    @Published var isCloudBusy: Bool = false
    /// Le serveur sait envoyer un lien pour changer de mot de passe.
    @Published var canResetPassword: Bool = false

    var isCloudLoggedIn: Bool {
        guard let t = cloudToken, !t.isEmpty, let e = cloudEmail, !e.isEmpty else { return false }
        return true
    }

    init() {
        let defaults = UserDefaults.standard
        let savedCurrency = defaults.string(forKey: "pricedex_currency") ?? "EUR"
        self.selectedCurrency = savedCurrency
        self.privacyMode = defaults.bool(forKey: "pricedex_privacy_mode")
        self.cloudServerUrl = defaults.string(forKey: "pricedex_cloud_url") ?? Self.defaultApiBaseURL
        self.cloudEmail = defaults.string(forKey: "pricedex_cloud_email")
        self.cloudToken = defaults.string(forKey: "pricedex_cloud_token")
        self.cloudLastSync = defaults.string(forKey: "pricedex_cloud_last_sync")

        let docs = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first!
        let dbPath = docs.appendingPathComponent("pricedex.db").path
        self.engine = try! PriceDexEngine(dbPath: dbPath)
        // Noms des cartes et libellés du moteur dans la langue de l'app.
        engine.setLanguage(language: AppLanguage.code)

        // Le catalogue embarqué et ses cotes s'installent en tâche de fond après
        // l'ouverture : quelques secondes sur un téléphone, que l'app ne doit pas passer figée.
        let needsCatalog = !defaults.bool(forKey: Self.catalogMarker)
            && Bundle.main.path(forResource: "pricedex-catalog", ofType: "db") != nil

        self.portfolio = try! engine.getPortfolioSummary(currency: savedCurrency, binderId: nil)
        self.sets = (try? engine.listSets()) ?? []
        self.alerts = (try? engine.checkTriggeredAlerts()) ?? []
        self.cards = (try? engine.searchCardsByGame(query: "", game: nil, limit: 300)) ?? []
        self.trade = try! engine.createTradeSession(currency: savedCurrency)
        self.priceFeedUpdatedAt = engine.priceFeedUpdatedAt()
        self.isInstallingCatalog = needsCatalog
        Task { await self.installBundledData(needsCatalog: needsCatalog) }
    }

    /// Fusionne le catalogue embarqué puis applique les cotes embarquées, hors du fil principal.
    /// Le marqueur n'est posé qu'après une fusion réussie : en cas d'échec, l'essai reprend.
    func installBundledData(needsCatalog: Bool) async {
        let box = EngineBox(engine: engine)
        let snapshot = Bundle.main.path(forResource: "pricedex-catalog", ofType: "db")
        let pricesPath = Bundle.main.path(forResource: "prices", ofType: "json")
        let result = await Task.detached(priority: .userInitiated) { () -> Result<Void, Error> in
            do {
                if needsCatalog, let snapshot {
                    _ = try box.engine.mergeCatalogSnapshot(snapshotPath: snapshot)
                }
                if box.engine.priceFeedUpdatedAt() == nil, let pricesPath,
                   let json = try? String(contentsOfFile: pricesPath, encoding: .utf8) {
                    _ = try box.engine.applyPriceFeedJson(json: json)
                }
                return .success(())
            } catch {
                return .failure(error)
            }
        }.value
        isInstallingCatalog = false
        switch result {
        case .success:
            if needsCatalog { UserDefaults.standard.set(true, forKey: Self.catalogMarker) }
            catalogError = nil
        case .failure(let error):
            catalogError = tr("Installation du catalogue incomplète : \(Self.describe(error))")
        }
        sets = (try? engine.listSets()) ?? sets
        cards = (try? engine.searchCardsByGame(query: searchQuery, game: selectedGame, limit: 300)) ?? cards
        sealedIndex = [:]
        priceFeedUpdatedAt = engine.priceFeedUpdatedAt()
        refreshPortfolio()
        if needsCatalog { await syncPricesFromNetwork() }
    }

    func retryCatalogInstall() {
        guard !isInstallingCatalog else { return }
        isInstallingCatalog = true
        catalogError = nil
        let needsCatalog = !UserDefaults.standard.bool(forKey: Self.catalogMarker)
        Task { await installBundledData(needsCatalog: needsCatalog) }
    }

    /// Jour des cotes, « 21 décembre » ; `nil` tant qu'aucune n'est chargée.
    var priceFeedDay: String? {
        guard let raw = priceFeedUpdatedAt, let date = isoDayParser.date(from: String(raw.prefix(10))) else { return nil }
        let f = DateFormatter()
        f.locale = AppLanguage.locale
        f.setLocalizedDateFormatFromTemplate("dMMMM")
        return f.string(from: date)
    }

    private func persistCloudSession() {
        let d = UserDefaults.standard
        d.set(cloudServerUrl.trimmingCharacters(in: .whitespacesAndNewlines), forKey: "pricedex_cloud_url")
        d.set(cloudEmail, forKey: "pricedex_cloud_email")
        d.set(cloudToken, forKey: "pricedex_cloud_token")
        d.set(cloudLastSync, forKey: "pricedex_cloud_last_sync")
    }

    func cloudLogout() {
        // Révoque aussi le jeton côté serveur, sans attendre la réponse.
        if let token = cloudToken {
            let base = cloudServerUrl.trimmingCharacters(in: .whitespacesAndNewlines).trimmingCharacters(in: CharacterSet(charactersIn: "/"))
            if let url = URL(string: "\(base)/api/v1/auth/logout") {
                var req = URLRequest(url: url)
                req.httpMethod = "POST"
                req.timeoutInterval = 20
                req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
                Task { _ = try? await URLSession.shared.data(for: req) }
            }
        }
        cloudEmail = nil
        cloudToken = nil
        cloudLastSync = nil
        cloudStatusMessage = tr("Déconnecté.")
        persistCloudSession()
    }

    /// Supprime le compte, sa collection en ligne et toutes ses sessions sur le serveur,
    /// puis déconnecte l'appareil. La collection locale est conservée.
    func cloudDeleteAccount() async {
        guard !isCloudBusy, let token = cloudToken else { return }
        isCloudBusy = true
        cloudStatusMessage = tr("Suppression du compte…")
        defer { isCloudBusy = false }

        let base = cloudServerUrl.trimmingCharacters(in: .whitespacesAndNewlines).trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        guard let url = URL(string: "\(base)/api/v1/auth/account") else {
            cloudStatusMessage = tr("URL du serveur invalide")
            return
        }
        var req = URLRequest(url: url)
        req.httpMethod = "DELETE"
        req.timeoutInterval = 65
        req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        req.setValue(pricedexUserAgent, forHTTPHeaderField: "User-Agent")

        guard let (_, resp) = try? await URLSession.shared.data(for: req),
              let http = resp as? HTTPURLResponse else {
            cloudStatusMessage = tr("Serveur injoignable. Le compte n'a pas été supprimé ; réessaie plus tard.")
            return
        }
        // 401 : compte déjà supprimé ou session expirée ; il ne reste rien à effacer avec ce jeton.
        guard http.statusCode == 204 || http.statusCode == 401 else {
            cloudStatusMessage = tr("Le serveur a refusé la suppression (HTTP \(http.statusCode)). Réessaie plus tard.")
            return
        }
        cloudEmail = nil
        cloudToken = nil
        cloudLastSync = nil
        persistCloudSession()
        cloudStatusMessage = tr("Compte supprimé. La collection de ce téléphone est conservée.")
    }

    /// Télécharge toutes les données du compte (export RGPD) dans un fichier JSON temporaire,
    /// à partager ou enregistrer. Renvoie l'adresse du fichier, ou nil en cas d'échec.
    func cloudExportAccount() async -> URL? {
        guard !isCloudBusy, let token = cloudToken else { return nil }
        isCloudBusy = true
        cloudStatusMessage = tr("Téléchargement des données du compte…")
        defer { isCloudBusy = false }

        let base = cloudServerUrl.trimmingCharacters(in: .whitespacesAndNewlines).trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        guard let url = URL(string: "\(base)/api/v1/auth/account") else {
            cloudStatusMessage = tr("URL du serveur invalide")
            return nil
        }
        var req = URLRequest(url: url)
        req.httpMethod = "GET"
        req.timeoutInterval = 65
        req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        req.setValue("application/json", forHTTPHeaderField: "Accept")
        req.setValue(pricedexUserAgent, forHTTPHeaderField: "User-Agent")

        guard let (data, resp) = try? await URLSession.shared.data(for: req),
              let http = resp as? HTTPURLResponse else {
            cloudStatusMessage = tr("Serveur injoignable. Réessaie plus tard.")
            return nil
        }
        guard http.statusCode == 200 else {
            cloudStatusMessage = tr("Export impossible (HTTP \(http.statusCode)).")
            return nil
        }
        let file = FileManager.default.temporaryDirectory.appendingPathComponent("pepite-compte.json")
        do {
            try data.write(to: file, options: .atomic)
        } catch {
            cloudStatusMessage = tr("Export impossible : \(error.localizedDescription)")
            return nil
        }
        cloudStatusMessage = tr("Données téléchargées : choisis où les enregistrer ou les envoyer.")
        return file
    }

    func cloudAuthenticate(email: String, password: String, isRegister: Bool) async {
        guard !isCloudBusy else { return }
        isCloudBusy = true
        cloudStatusMessage = tr("Connexion au serveur Render…")
        defer { isCloudBusy = false }

        let base = cloudServerUrl.trimmingCharacters(in: .whitespacesAndNewlines).trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        let path = isRegister ? "/api/v1/auth/register" : "/api/v1/auth/login"
        guard let url = URL(string: "\(base)\(path)"),
              let body = try? JSONSerialization.data(withJSONObject: ["email": email.trimmingCharacters(in: .whitespaces), "password": password, "lang": AppLanguage.code]) else {
            cloudStatusMessage = tr("URL ou identifiants invalides")
            return
        }
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.timeoutInterval = 65
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.setValue(pricedexUserAgent, forHTTPHeaderField: "User-Agent")
        req.httpBody = body

        guard let (data, resp) = try? await URLSession.shared.data(for: req),
              let http = resp as? HTTPURLResponse else {
            cloudStatusMessage = tr("Serveur injoignable")
            return
        }
        guard (200...299).contains(http.statusCode),
              let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let token = obj["bearer_token"] as? String,
              let normalizedEmail = obj["email"] as? String else {
            let errText = String(data: data, encoding: .utf8) ?? "HTTP \(http.statusCode)"
            cloudStatusMessage = Self.translateServerError(errText)
            return
        }
        cloudEmail = normalizedEmail
        cloudToken = token
        persistCloudSession()
        isCloudBusy = false
        await syncCloudCollection()
    }

    /// Messages du serveur traduits pour l'utilisateur.
    static func translateServerError(_ raw: String) -> String {
        let lower = raw.lowercased()
        if lower.contains("already exists") { return tr("Ce compte existe déjà. Essaie de te connecter.") }
        if lower.contains("invalid credentials") { return tr("Email ou mot de passe incorrect.") }
        if lower.contains("min 8") { return tr("Email invalide ou mot de passe trop court (8 car. min).") }
        if lower.contains("too many attempts") { return tr("Trop d'essais. Réessaie dans 15 minutes.") }
        if lower.contains("cloud accounts disabled") {
            return tr("Ce serveur n'a pas de stockage durable : la synchronisation y est désactivée.")
        }
        return raw
    }

    private var cloudBase: String {
        cloudServerUrl.trimmingCharacters(in: .whitespacesAndNewlines).trimmingCharacters(in: CharacterSet(charactersIn: "/"))
    }

    /// Demande au serveur s'il peut envoyer des e-mails : sans cela, « Mot de passe oublié » reste masqué.
    func refreshAuthFeatures() async {
        guard let url = URL(string: "\(cloudBase)/api/v1/auth/features") else { return }
        var req = URLRequest(url: url)
        req.timeoutInterval = 65
        req.setValue(pricedexUserAgent, forHTTPHeaderField: "User-Agent")
        guard let (data, resp) = try? await URLSession.shared.data(for: req),
              (resp as? HTTPURLResponse)?.statusCode == 200,
              let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            canResetPassword = false
            return
        }
        canResetPassword = obj["password_reset"] as? Bool ?? false
    }

    /// Demande un lien pour choisir un nouveau mot de passe. La réponse est la même que le compte
    /// existe ou non, pour ne pas révéler qui est inscrit.
    func requestPasswordReset(email: String) async {
        guard !isCloudBusy else { return }
        isCloudBusy = true
        defer { isCloudBusy = false }
        guard let url = URL(string: "\(cloudBase)/api/v1/auth/password/forgot"),
              let body = try? JSONSerialization.data(withJSONObject: [
                  "email": email.trimmingCharacters(in: .whitespaces), "lang": AppLanguage.code,
              ]) else {
            cloudStatusMessage = tr("URL du serveur invalide")
            return
        }
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.timeoutInterval = 65
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.setValue(pricedexUserAgent, forHTTPHeaderField: "User-Agent")
        req.httpBody = body
        guard let (data, resp) = try? await URLSession.shared.data(for: req),
              let http = resp as? HTTPURLResponse else {
            cloudStatusMessage = tr("Serveur injoignable. Réessaie plus tard.")
            return
        }
        cloudStatusMessage = (200...299).contains(http.statusCode)
            ? tr("Si un compte existe pour cette adresse, un lien vient d'y être envoyé. Pense aux indésirables.")
            : Self.translateServerError(String(data: data, encoding: .utf8) ?? "HTTP \(http.statusCode)")
    }

    func syncCloudCollection() async {
        guard let token = cloudToken, !token.isEmpty, !isCloudBusy else { return }
        isCloudBusy = true
        cloudStatusMessage = tr("Synchronisation (réveil Render si en veille)…")
        defer { isCloudBusy = false }

        let base = cloudServerUrl.trimmingCharacters(in: .whitespacesAndNewlines).trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        guard let url = URL(string: "\(base)/api/v1/sync/collection"),
              let localJson = try? engine.exportSyncJson(),
              let localData = localJson.data(using: .utf8),
              let entriesObj = try? JSONSerialization.jsonObject(with: localData),
              let body = try? JSONSerialization.data(withJSONObject: ["entries": entriesObj]) else {
            cloudStatusMessage = tr("Erreur d'export local")
            return
        }
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.timeoutInterval = 65
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        req.setValue(pricedexUserAgent, forHTTPHeaderField: "User-Agent")
        req.httpBody = body

        guard let (data, resp) = try? await URLSession.shared.data(for: req),
              let http = resp as? HTTPURLResponse else {
            cloudStatusMessage = tr("Serveur injoignable")
            return
        }
        if http.statusCode == 401 {
            cloudStatusMessage = tr("Session expirée (Render a peut-être redémarré). Reconnecte-toi.")
            return
        }
        guard (200...299).contains(http.statusCode),
              let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let remoteEntries = obj["entries"],
              let remoteData = try? JSONSerialization.data(withJSONObject: remoteEntries),
              let remoteStr = String(data: remoteData, encoding: .utf8) else {
            cloudStatusMessage = tr("Échec synchro HTTP \(http.statusCode)")
            return
        }
        let merged = (try? engine.mergeSyncJson(payloadJson: remoteStr)) ?? 0
        let totalCloud = obj["total_cloud_entries"] as? Int ?? 0
        let fmt = DateFormatter()
        fmt.locale = AppLanguage.locale
        fmt.setLocalizedDateFormatFromTemplate("ddMMHHmm")
        cloudLastSync = fmt.string(from: Date())
        cloudStatusMessage = tr("Synchronisé · \(totalCloud) élément(s) cloud (\(Int(merged)) reçu(s))")
        persistCloudSession()
        refreshPortfolio()
    }

    func syncPricesFromNetwork() async {
        // Pendant l'installation du catalogue livré, la synchro attend : elle est relancée à la fin.
        guard !isSyncingPrices, !isInstallingCatalog else { return }
        isSyncingPrices = true
        defer { isSyncingPrices = false }
        // Le catalogue d'abord : les nouvelles cartes sont cotées tout de suite.
        let updatedCatalog = await syncCatalogFromNetwork()
        let updatedLanguages = await syncLanguages()
        let newCatalog = updatedCatalog || updatedLanguages
        guard let body = await Self.download(Self.defaultPriceFeedURL) else {
            priceSyncFailed = true
            if newCatalog { showNewCatalog() }
            return
        }
        priceSyncFailed = false
        let box = EngineBox(engine: engine)
        let updated = await Task.detached(priority: .userInitiated) {
            (try? box.engine.applyPriceFeedJson(json: body)) ?? 0
        }.value
        priceFeedUpdatedAt = engine.priceFeedUpdatedAt()
        if newCatalog {
            showNewCatalog()
        } else if updated > 0 {
            refreshPortfolio()
            cards = (try? engine.searchCardsByGame(query: searchQuery, game: selectedGame, limit: 300)) ?? cards
        }
        await PriceAlertNotifier.notifyNewAlerts(engine: engine)
    }

    /// Nouvelles extensions, cartes et corrections parues depuis la version de l'app. `catalog.json`
    /// (une ligne) dit s'il y a du nouveau ; le reste n'est téléchargé que dans ce cas. Vrai si le
    /// catalogue a changé. En cas d'échec, l'essai reprend à la synchro suivante.
    private func syncCatalogFromNetwork() async -> Bool {
        struct Announced: Decodable { let revision: String }
        let base = URL(string: PriceFeedClient.baseURL)!
        guard let line = await Self.download(base.appendingPathComponent("catalog.json")),
              let announced = try? JSONDecoder().decode(Announced.self, from: Data(line.utf8)),
              !announced.revision.isEmpty, announced.revision != engine.catalogRevision(),
              let update = await Self.download(base.appendingPathComponent("catalog-update.json"), timeout: 30)
        else { return false }
        let box = EngineBox(engine: engine)
        return await Task.detached(priority: .userInitiated) {
            (try? box.engine.applyCatalogUpdateJson(json: update)) != nil
        }.value
    }

    // MARK: - Cartes coréennes et chinoises

    /// Langues ajoutées par l'utilisateur : nouvelles cartes et cotes du jour. Une langue présente dans sa
    /// collection sans être installée (sauvegarde restaurée) l'est ici. Vrai si quelque chose a changé.
    private func syncLanguages() async -> Bool {
        await readLanguagePacks()
        var changed = false
        for pack in languagePacks {
            if pack.outdated {
                if await install(pack) { changed = true }
            } else if pack.installed, await applyPrices(of: pack) {
                changed = true
            }
        }
        if changed { await readLanguagePacks() }
        return changed
    }

    /// Ce que le sommaire propose ; la liste d'avant reste affichée hors ligne.
    private func readLanguagePacks() async {
        guard let index = await Self.download(Self.languageFile("packs.json")),
              let packs = try? engine.languagePacks(indexJson: index) else { return }
        languagePacks = packs
    }

    private func install(_ pack: FfiLanguagePack) async -> Bool {
        guard let cards = await Self.download(Self.languageFile(pack.file), timeout: 30) else { return false }
        let box = EngineBox(engine: engine)
        let added = await Task.detached(priority: .userInitiated) {
            (try? box.engine.applyLanguagePackJson(json: cards)) != nil
        }.value
        if added { _ = await applyPrices(of: pack) }
        return added
    }

    private func applyPrices(of pack: FfiLanguagePack) async -> Bool {
        guard let file = pack.prices, let prices = await Self.download(Self.languageFile(file), timeout: 30) else { return false }
        let box = EngineBox(engine: engine)
        return await Task.detached(priority: .userInitiated) {
            ((try? box.engine.applyPriceFeedJson(json: prices)) ?? 0) > 0
        }.value
    }

    private static func languageFile(_ name: String) -> URL {
        URL(string: PriceFeedClient.baseURL)!.appendingPathComponent("languages").appendingPathComponent(name)
    }

    /// Ajoute les cartes d'une langue au catalogue.
    func addLanguage(_ pack: FfiLanguagePack) async {
        await changeLanguages(pack, failure: tr("Ces cartes n'ont pas pu être téléchargées. Vérifie ta connexion, puis réessaie.")) {
            await self.install(pack)
        }
    }

    /// Retire les cartes d'une langue ; celles de la collection restent.
    func removeLanguage(_ pack: FfiLanguagePack) async {
        let box = EngineBox(engine: engine)
        await changeLanguages(pack, failure: tr("Ces cartes n'ont pas pu être retirées.")) {
            await Task.detached(priority: .userInitiated) {
                (try? box.engine.removeLanguagePack(language: pack.language)) != nil
            }.value
        }
    }

    private func changeLanguages(_ pack: FfiLanguagePack, failure: String, change: () async -> Bool) async {
        guard busyLanguage == nil else { return }
        busyLanguage = pack.language
        defer { busyLanguage = nil }
        languageError = nil
        guard await change() else {
            languageError = failure
            return
        }
        await readLanguagePacks()
        let all = (try? engine.listSets()) ?? sets
        if !catalogFilters(all).contains(where: { $0.code == selectedGame }) { selectedGame = nil }
        showNewCatalog()
    }

    private func showNewCatalog() {
        sets = (try? engine.listSets()) ?? sets
        cards = (try? engine.searchCardsByGame(query: searchQuery, game: selectedGame, limit: 300)) ?? cards
        sealedIndex = [:]
        refreshPortfolio()
    }

    private static func download(_ url: URL, timeout: TimeInterval = 15) async -> String? {
        var request = URLRequest(url: url)
        request.timeoutInterval = timeout
        request.setValue(pricedexUserAgent, forHTTPHeaderField: "User-Agent")
        guard let (data, response) = try? await URLSession.shared.data(for: request),
              let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode) else { return nil }
        return String(data: data, encoding: .utf8)
    }

    func setCurrency(_ currency: String) {
        selectedCurrency = currency
        UserDefaults.standard.set(currency, forKey: "pricedex_currency")
        // Une table d'échange vide suit la devise choisie ; une table garnie la garde jusqu'au bout.
        if tradeItems.isEmpty, trade.currency != currency {
            resetTrade()
        }
        refreshPortfolio()
    }

    func togglePrivacy() {
        privacyMode.toggle()
        UserDefaults.standard.set(privacyMode, forKey: "pricedex_privacy_mode")
        updateWidgets()
    }

    func setGame(_ game: String?) {
        selectedGame = game
        cards = (try? engine.searchCardsByGame(query: searchQuery, game: game, limit: 300)) ?? []
    }

    func search(_ query: String) {
        searchQuery = query
        cards = (try? engine.searchCardsByGame(query: query, game: selectedGame, limit: 300)) ?? []
    }

    func createCustomBinder(name: String, game: String, language: String, targetSetId: String?) {
        _ = try? engine.createCustomBinder(name: name, game: game, language: language, targetSetId: targetSetId)
        refreshPortfolio()
    }

    /// Widgets de l'écran d'accueil : à rappeler quand ce qu'ils montrent change.
    func updateWidgets() {
        let d = WidgetSnapshot.defaults
        d.set(formatMoney(portfolio.totalMarketValueCents, currency: selectedCurrency, hidden: privacyMode), forKey: WidgetSnapshot.valueKey)
        d.set(portfolio.roiPercent, forKey: WidgetSnapshot.roiKey)
        d.set(privacyMode, forKey: WidgetSnapshot.privacyKey)
        WidgetSnapshot.save(WidgetContent(
            set: followedSet(
                pinnedId: UserDefaults.standard.string(forKey: PrefKeys.pinnedSet) ?? "",
                sets: sets, ownedBySet: (try? engine.ownedCardCountBySet()) ?? [:]
            ),
            movers: (analytics?.topMovers ?? []).prefix(PriceMoversCard.shown).map { mover in
                let cents = engine.convertEurCents(amountEurCents: mover.currentCents, toCurrency: selectedCurrency)
                return .init(
                    id: mover.cardId, name: mover.name,
                    price: privacyMode ? nil : formatMoney(cents, currency: selectedCurrency),
                    change: formatPercent(Double(mover.deltaPercent)), up: mover.deltaPercent >= 0
                )
            }
        ))
        WidgetCenter.shared.reloadAllTimelines()
    }

    @discardableResult
    func addCard(_ card: FfiCard) -> Bool {
        quickAddCard(
            cardId: card.id,
            name: card.name,
            purchasePriceCents: card.marketPriceEurCents,
            notes: nil
        )
    }

    @discardableResult
    func addBinderSlot(_ slot: FfiBinderSlot) -> Bool {
        quickAddCard(
            cardId: slot.cardId,
            name: slot.name,
            purchasePriceCents: slot.marketPriceEurCents,
            notes: nil
        )
    }

    /// Ajout depuis le scanner photo ; `nil` si la carte n'a pas pu être enregistrée (`addCardError` le dit).
    func addScannedCard(_ request: FfiAddCardRequest, detail: FfiCardDetail) -> ScannedCard? {
        do {
            let entryId = try engine.addCardToCollection(input: request)
            refreshPortfolio()
            return ScannedCard(entryId: entryId, detail: detail, request: request)
        } catch {
            addCardError = tr("\(detail.card.name) n'a pas été ajoutée à la collection : \(Self.describe(error))")
            return nil
        }
    }

    /// Produit scellé reconnu par le scanner ; `nil` s'il n'a pas pu être enregistré.
    func addScannedSealed(_ product: FfiSealedProduct) -> ScannedCard? {
        do {
            let entryId = try engine.addSealedToCollection(input: FfiAddSealedRequest(
                catalogId: product.id,
                language: product.language,
                quantity: 1,
                purchasePriceCents: nil,
                purchaseCurrency: "EUR",
                notes: nil
            ))
            refreshPortfolio()
            return ScannedCard(
                entryId: entryId, cardId: product.id, name: product.name, summary: tr("Produit scellé"),
                imageUrl: sealedImageUrl(product.id), quantity: 1, unitCents: product.marketPriceEurCents, isSealed: true
            )
        } catch {
            addCardError = tr("\(product.name) n'a pas été ajouté à la collection : \(Self.describe(error))")
            return nil
        }
    }

    /// Lit un fichier de collection sans rien enregistrer. Quelques secondes pour des milliers de lignes.
    func readCollectionFile(_ content: Data) async throws -> [FfiImportRow] {
        let box = EngineBox(engine: engine)
        return try await Task.detached(priority: .userInitiated) {
            try box.engine.readCollectionFile(content: content)
        }.value
    }

    /// Ajoute les lignes relues, toutes ou aucune.
    func importCollectionRows(_ rows: [FfiImportRow]) async throws {
        let box = EngineBox(engine: engine)
        _ = try await Task.detached(priority: .userInitiated) {
            try box.engine.importCollectionRows(rows: rows)
        }.value
        refreshPortfolio()
    }

    /// Retire une carte ajoutée pendant la séance de scan.
    func removeScannedCard(_ card: ScannedCard) -> Bool {
        do {
            _ = try engine.removeCollectionEntry(entryId: card.entryId)
            refreshPortfolio()
            return true
        } catch {
            addCardError = tr("\(card.name) n'a pas été retirée : \(Self.describe(error))")
            return false
        }
    }

    /// Ajout en un geste (recherche, classeur) : la finition est celle du catalogue,
    /// comme dans la fiche carte, et la carte n'est rangée dans aucun classeur, comme sur Android
    /// (un classeur imposé, « Master Set 151 », recevait même des cartes d'autres séries).
    /// En cas d'échec, `addCardError` porte le message à afficher et la fonction renvoie `false`.
    private func quickAddCard(cardId: String, name: String, purchasePriceCents: Int64?, notes: String?) -> Bool {
        do {
            let finish = try engine.getCardDetail(cardId: cardId).defaultFinish
            let req = FfiAddCardRequest(
                catalogId: cardId,
                binderId: nil,
                language: "FR",
                finish: finish,
                condition: "NM",
                gradedCompany: nil,
                gradedScore: nil,
                gradedCert: nil,
                quantity: 1,
                purchasePriceCents: purchasePriceCents,
                purchaseCurrency: "EUR",
                notes: notes
            )
            _ = try engine.addCardToCollection(input: req)
        } catch {
            addCardError = tr("\(name) n'a pas été ajoutée à la collection : \(Self.describe(error))")
            return false
        }
        refreshPortfolio()
        return true
    }

    /// Message lisible d'une erreur du moteur. La description générée par UniFFI affiche
    /// le nom du cas Swift (`FfiError.Database(msg: …)`) : on n'en garde que le message.
    nonisolated static func describe(_ error: Error) -> String {
        guard let ffiError = error as? FfiError else { return error.localizedDescription }
        switch ffiError {
        case .Database(let msg), .Vision(let msg), .Trade(let msg), .InvalidArgument(let msg):
            return msg
        }
    }

    func refreshPortfolio() {
        if let summary = try? engine.getPortfolioSummary(currency: selectedCurrency, binderId: nil) {
            portfolio = summary
        }
        analytics = try? engine.getPortfolioAnalytics()
        ownedCardIndex = Dictionary(((try? engine.listOwnedCards()) ?? []).map { ($0.id, $0) },
                                    uniquingKeysWith: { first, _ in first })
        if sealedIndex.isEmpty {
            sealedIndex = Dictionary(((try? engine.listSealedProducts()) ?? []).map { ($0.id, $0) },
                                     uniquingKeysWith: { first, _ in first })
        }
        let changes = ((try? engine.ownedPriceChanges(days: 7)) ?? []).map { (priceChangeKey($0.itemKind, $0.catalogId), $0) }
        ownedItems = PriceDex.ownedItems(
            entries: portfolio.entries, cards: ownedCardIndex, sealed: sealedIndex, sets: sets,
            changes: Dictionary(changes, uniquingKeysWith: { first, _ in first })
        )
        binders = setBinders(items: ownedItems, sets: sets, ownedBySet: (try? engine.ownedCardCountBySet()) ?? [:])
        tradeHistory = (try? engine.listTradeHistory()) ?? []
        alerts = (try? engine.checkTriggeredAlerts()) ?? []
        revision += 1
        updateWidgets()
    }

    /// Retire un objet de la collection (demandé depuis l'accueil ou l'onglet Collection).
    func removeItem(_ item: OwnedItem) {
        do {
            _ = try engine.removeCollectionEntry(entryId: item.entry.entryId)
            refreshPortfolio()
        } catch {
            addCardError = tr("\(item.name) n'a pas été retirée : \(Self.describe(error))")
        }
    }

    func completeCurrentTrade() {
        if (try? engine.completeTradeSession(sessionId: trade.sessionId)) != nil {
            resetTrade()
            refreshPortfolio()
        }
    }

    /// Nouvelle table d'échange vide, dans la devise choisie.
    func resetTrade() {
        if let fresh = try? engine.createTradeSession(currency: selectedCurrency) {
            trade = fresh
            tradeQrUri = nil
            tradeItems = []
        }
    }

    /// Pose une carte sur la table : sa cote convertie dans la devise de l'échange, ou 0
    /// (« sans cote ») si elle n'en a pas, plutôt qu'un prix inventé.
    func addTradeItem(side: String, card: FfiCard) {
        let value = card.marketPriceEurCents.map {
            engine.convertEurCents(amountEurCents: $0, toCurrency: trade.currency)
        } ?? 0
        if let updated = try? engine.addTradeItem(
            sessionId: trade.sessionId,
            side: side,
            catalogId: card.id,
            displayName: nameWithNumber(card.name, card.number),
            unitValueCents: value,
            quantity: 1
        ) {
            applyTrade(updated)
        }
    }

    func removeTradeItem(_ itemId: String) {
        if let updated = try? engine.removeTradeItem(sessionId: trade.sessionId, itemId: itemId) {
            applyTrade(updated)
        }
    }

    private func applyTrade(_ updated: FfiTradeBalance) {
        trade = updated
        tradeItems = (try? engine.listTradeItems(sessionId: updated.sessionId)) ?? []
        tradeQrUri = tradeItems.isEmpty ? nil : try? engine.getTradeQrUri(sessionId: updated.sessionId)
    }

    func importTradeQr(_ uri: String) {
        if let imported = try? engine.importTradeQrUri(qrUri: uri) {
            applyTrade(imported)
        }
    }
}
