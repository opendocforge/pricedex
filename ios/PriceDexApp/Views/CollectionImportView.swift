import SwiftUI
import UniformTypeIdentifiers

/// Importer une collection venue d'ailleurs : choisir le fichier, relire, ajouter.
struct CollectionImportView: View {
    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject var store: PriceDexStore

    @State private var review: ImportReview?
    @State private var stage = ImportStage.ready
    @State private var busy = false
    @State private var errorText: String?
    @State private var addedCount: Int?
    @State private var pickingFile = false
    @State private var pasting = false
    @State private var pastedText = ""

    /// `review` : une liste déjà lue, à relire tout de suite.
    init(review: ImportReview? = nil) {
        _review = State(initialValue: review)
        _stage = State(initialValue: review?.firstStage ?? .ready)
    }

    var body: some View {
        NavigationStack {
            Group {
                if let addedCount {
                    done(addedCount)
                } else if review != nil {
                    reviewing
                } else {
                    start
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(Obsidian.background)
            .navigationTitle("Importer une collection")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Fermer") { dismiss() } }
            }
        }
        // Beaucoup d'applications rangent leurs CSV sous un type générique : tous les fichiers sont proposés.
        .fileImporter(isPresented: $pickingFile, allowedContentTypes: [.data]) { result in
            switch result {
            case .success(let url): read(url)
            case .failure(let error): errorText = error.localizedDescription
            }
        }
    }

    // MARK: Choisir le fichier

    private var start: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                Text("Choisis le fichier exporté par ton ancienne application, ou ton propre tableur (CSV ou Excel). Tu verras chaque carte avant de l'ajouter.")
                    .foregroundStyle(Obsidian.textPrimary)
                Text("Colonnes reconnues : nom, numéro, extension, quantité, langue, état, version, note de gradation, prix d'achat et date.")
                    .font(.app(.subheadline))
                    .foregroundStyle(Obsidian.textSecondary)
                errorLine
                if busy {
                    HStack(spacing: 12) {
                        ProgressView()
                        Text("Lecture du fichier et recherche des cartes…").foregroundStyle(Obsidian.textPrimary)
                    }
                    .frame(minHeight: 48)
                } else {
                    if pasting { pasteField }
                    wideButton("Choisir un fichier", primary: !pasting) { pickingFile = true }
                    if !pasting {
                        wideButton("Coller une liste", primary: false) { pasting = true }
                    }
                }
            }
            .padding(20)
        }
    }

    @ViewBuilder private var pasteField: some View {
        TextField("Colle ici ta liste, titres des colonnes compris", text: $pastedText, axis: .vertical)
            .lineLimit(4...8)
            .autocorrectionDisabled()
            .textInputAutocapitalization(.never)
            .padding(12)
            .background(RoundedRectangle(cornerRadius: 12).fill(Obsidian.surfaceElevated))
        wideButton("Lire la liste", primary: true) { read(Data(pastedText.utf8)) }
            .disabled(pastedText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
    }

    @ViewBuilder private var errorLine: some View {
        if let errorText {
            Text(verbatim: errorText)
                .font(.app(.subheadline))
                .foregroundStyle(Obsidian.danger)
        }
    }

    private func wideButton(_ title: LocalizedStringKey, primary: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(title)
                .font(.app(.body, .semibold))
                .foregroundStyle(primary ? Obsidian.onAccent : Obsidian.textPrimary)
                .frame(maxWidth: .infinity, minHeight: 50)
                .background {
                    if primary { Capsule().fill(Obsidian.accent) }
                }
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }

    private func read(_ url: URL) {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        do {
            read(try Data(contentsOf: url))
        } catch {
            errorText = error.localizedDescription
        }
    }

    private func read(_ content: Data) {
        busy = true
        errorText = nil
        Task {
            do {
                let rows = try await store.readCollectionFile(content)
                if rows.isEmpty {
                    errorText = tr("Ce fichier ne contient aucune carte.")
                } else {
                    let fresh = ImportReview(rows: rows)
                    stage = fresh.firstStage
                    review = fresh
                }
            } catch {
                errorText = tr("Fichier illisible : \(PriceDexStore.describe(error))")
            }
            busy = false
        }
    }

    // MARK: Relire

    private var reviewing: some View {
        VStack(spacing: 0) {
            stageTabs
                .padding(.horizontal, 20)
                .padding(.vertical, 12)
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 0) {
                    switch stage {
                    case .ready:
                        ForEach(lines, id: \.self) { index in readyRow(index) }
                    case .check:
                        hint(lines.isEmpty ? "Tout est vérifié." : "Plusieurs cartes correspondent. Touche la tienne.")
                        if lines.count > 1 {
                            Button("Garder la première carte proposée partout") { review?.acceptAll() }
                                .font(.app(.subheadline, .semibold))
                                .foregroundStyle(Obsidian.textPrimary)
                                .frame(minHeight: 44)
                        }
                        ForEach(lines, id: \.self) { index in checkRow(index) }
                    case .missing:
                        hint("Ces lignes ne correspondent à aucune carte du catalogue. Ajoute-les depuis la recherche ou le scanner.")
                        ForEach(lines, id: \.self) { index in writtenLine(index).padding(.vertical, 10) }
                    }
                }
                .padding(.horizontal, 20)
                .padding(.bottom, 12)
            }
            VStack(spacing: 4) {
                errorLine
                addButton
                wideButton("Choisir un autre fichier", primary: false) {
                    review = nil
                    errorText = nil
                }
            }
            .padding(.horizontal, 20)
            .padding(.top, 8)
        }
    }

    private var lines: [Int] { review?.lines(stage) ?? [] }

    private var addButton: some View {
        let count = review?.cardCount ?? 0
        let ready = count > 0 && !busy
        return Button(action: importKept) {
            Text(verbatim: count == 1 ? tr("Ajouter 1 carte") : tr("Ajouter \(count) cartes"))
                .font(.app(.body, .semibold))
                .monospacedDigit()
                .foregroundStyle(Obsidian.onAccent)
                .frame(maxWidth: .infinity, minHeight: 50)
                .background(Capsule().fill(Obsidian.accent))
                .opacity(ready ? 1 : 0.4)
        }
        .buttonStyle(.plain)
        .disabled(!ready)
    }

    private var stageTabs: some View {
        HStack(spacing: 4) {
            ForEach(ImportStage.allCases, id: \.self) { tab in
                Button { stage = tab } label: {
                    VStack(spacing: 1) {
                        Text(verbatim: "\(review?.lines(tab).count ?? 0)")
                            .font(.app(.headline, .bold))
                            .monospacedDigit()
                            .foregroundStyle(Obsidian.textPrimary)
                        Text(label(tab))
                            .font(.app(.footnote))
                            .foregroundStyle(tab == stage ? Obsidian.textPrimary : Obsidian.textSecondary)
                            .lineLimit(1)
                            .minimumScaleFactor(0.8)
                    }
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 8)
                    .background {
                        if tab == stage { RoundedRectangle(cornerRadius: 11).fill(Obsidian.background) }
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(tab == stage ? .isSelected : [])
            }
        }
        .padding(4)
        .background(RoundedRectangle(cornerRadius: 14).fill(Obsidian.surfaceElevated))
    }

    private func label(_ stage: ImportStage) -> LocalizedStringKey {
        switch stage {
        case .ready: return "Reconnues"
        case .check: return "À vérifier"
        case .missing: return "Introuvables"
        }
    }

    private func hint(_ text: LocalizedStringKey) -> some View {
        Text(text)
            .font(.app(.subheadline))
            .foregroundStyle(Obsidian.textSecondary)
            .padding(.bottom, 4)
    }

    @ViewBuilder private func writtenLine(_ index: Int) -> some View {
        if let row = review?.rows[index] {
            Text("Ligne \(Int(row.line)) : \(row.written)")
                .font(.app(.subheadline, .semibold))
                .foregroundStyle(Obsidian.textPrimary)
        }
    }

    @ViewBuilder private func readyRow(_ index: Int) -> some View {
        if let review, let item = review.rows[index].item {
            let kept = review.kept.contains(index)
            let quantity = review.rows[index].quantity
            Button { self.review?.toggle(index) } label: {
                HStack(spacing: 12) {
                    CardArtwork(url: item.pictureUrl, cornerRadius: 4, product: item.itemKind != "card")
                        .frame(width: 36)
                    VStack(alignment: .leading, spacing: 1) {
                        Text(verbatim: quantity > 1 ? "\(item.name) ×\(quantity)" : item.name)
                            .font(.app(.subheadline, .semibold))
                            .foregroundStyle(Obsidian.textPrimary)
                        if !item.origin.isEmpty {
                            Text(verbatim: item.origin)
                                .font(.app(.footnote))
                                .foregroundStyle(Obsidian.textSecondary)
                        }
                        Text(verbatim: item.alreadyOwned ? tr("Déjà dans ta collection") : item.details)
                            .font(.app(.footnote))
                            .foregroundStyle(Obsidian.textSecondary)
                    }
                    .lineLimit(1)
                    Spacer(minLength: 0)
                    Image(systemName: kept ? "checkmark.circle.fill" : "circle")
                        .font(.system(size: 22))
                        .foregroundStyle(kept ? Obsidian.accent : Obsidian.textMuted)
                }
                .padding(.vertical, 8)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityAddTraits(kept ? .isSelected : [])
        }
    }

    /// Ligne incertaine : ce qui est écrit, puis les cartes possibles à toucher.
    private func checkRow(_ index: Int) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            writtenLine(index)
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(alignment: .top, spacing: 12) {
                    ForEach(review?.rows[index].candidates ?? [], id: \.catalogId) { item in
                        Button { review?.choose(item, for: index) } label: {
                            VStack(alignment: .leading, spacing: 4) {
                                CardArtwork(url: item.pictureUrl, name: item.name, product: item.itemKind != "card")
                                Text(verbatim: item.origin.isEmpty ? item.name : item.origin)
                                    .font(.app(.footnote))
                                    .foregroundStyle(Obsidian.textSecondary)
                                    .multilineTextAlignment(.leading)
                                    .lineLimit(3)
                            }
                            .frame(width: 92)
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Choisir \(item.name), \(item.origin)")
                    }
                }
            }
        }
        .padding(.vertical, 10)
    }

    private func importKept() {
        guard let review else { return }
        busy = true
        errorText = nil
        Task {
            do {
                try await store.importCollectionRows(review.keptRows)
                addedCount = review.cardCount
            } catch {
                errorText = PriceDexStore.describe(error)
            }
            busy = false
        }
    }

    // MARK: Terminé

    private func done(_ count: Int) -> some View {
        let leftCount = review?.leftCount ?? 0
        return VStack(spacing: 14) {
            Image(systemName: "checkmark.circle.fill")
                .font(.system(size: 48))
                .foregroundStyle(Obsidian.gain)
            Text(verbatim: count == 1 ? tr("1 carte ajoutée à ta collection.") : tr("\(count) cartes ajoutées à ta collection."))
                .font(.app(.headline, .bold))
                .foregroundStyle(Obsidian.textPrimary)
            if leftCount > 0 {
                Text(verbatim: leftCount == 1 ? tr("1 ligne n'a pas été ajoutée.") : tr("\(leftCount) lignes n'ont pas été ajoutées."))
                    .font(.app(.subheadline))
                    .foregroundStyle(Obsidian.textSecondary)
            }
            wideButton("Terminé", primary: true) { dismiss() }
        }
        .multilineTextAlignment(.center)
        .padding(24)
    }
}

private extension FfiImportItem {
    /// Le catalogue n'a pas d'image pour un scellé : son adresse se déduit de l'identifiant.
    var pictureUrl: String? { imageUrl ?? (itemKind == "card" ? nil : sealedImageUrl(catalogId)) }
}
