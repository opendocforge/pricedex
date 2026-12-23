import SwiftUI

// Ce que le scanner reconnaît en plus d'une carte nue : boîtiers de gradation et produits scellés.

/// Société et certificat lus sur l'étiquette, note à confirmer ou à corriger.
struct SlabPicker: View {
    let label: FfiSlabLabel
    @Binding var slab: SlabChoice?

    var body: some View {
        VStack(spacing: 6) {
            Group {
                if let cert = label.certNumber {
                    Text("Carte gradée \(label.company), certificat \(cert)")
                } else {
                    Text("Carte gradée \(label.company)")
                }
            }
            .font(.app(.subheadline, .semibold))
            .foregroundStyle(Obsidian.textPrimary)
            .multilineTextAlignment(.center)
            if let slab, slab.grade == nil {
                Text("Note illisible sur la photo : choisis-la.")
                    .font(.app(.footnote))
                    .foregroundStyle(Obsidian.textSecondary)
            }
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 6) {
                    ForEach(SlabChoice.grades(for: label), id: \.self) { grade in
                        FilterChip(label: gradeText(grade), active: slab?.grade == grade) {
                            slab = SlabChoice(label, grade: grade)
                        }
                    }
                    FilterChip(label: "Non gradée", active: slab == nil) { slab = nil }
                }
                .padding(.vertical, 1)
            }
        }
    }
}

/// Boîte, coffret, booster ou tin reconnu sur la photo.
struct SealedResultPanel: View {
    @EnvironmentObject var store: PriceDexStore
    let candidates: [FfiSealedCandidate]
    let maxHeight: CGFloat
    let onRescan: () -> Void
    let onOpenSealed: (String) -> Void
    let onAdded: (ScannedCard) -> Void

    @State private var chosen = 0
    @State private var showOthers: Bool

    init(
        candidates: [FfiSealedCandidate],
        maxHeight: CGFloat,
        onRescan: @escaping () -> Void,
        onOpenSealed: @escaping (String) -> Void,
        onAdded: @escaping (ScannedCard) -> Void
    ) {
        self.candidates = candidates
        self.maxHeight = maxHeight
        self.onRescan = onRescan
        self.onOpenSealed = onOpenSealed
        self.onAdded = onAdded
        _showOthers = State(initialValue: (candidates.first?.confidence ?? 0) < sureScanConfidence)
    }

    var body: some View {
        ScanPanelContainer(maxHeight: maxHeight) {
            if candidates.indices.contains(chosen) { summary(candidates[chosen]) }
        } footer: {
            Button {
                guard candidates.indices.contains(chosen) else { return }
                if let added = store.addScannedSealed(candidates[chosen].product) { onAdded(added) }
            } label: {
                Text("Ajouter")
                    .font(.app(size: 16, .bold))
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 4)
            }
            .buttonStyle(PrimaryButtonStyle())
            .padding(.bottom, 14)
        }
    }

    private func summary(_ candidate: FfiSealedCandidate) -> some View {
        let product = candidate.product
        return VStack(spacing: 0) {
            AsyncImage(url: sealedImageUrl(product.id).flatMap(URL.init(string:))) { image in
                image.resizable().scaledToFit()
            } placeholder: {
                RoundedRectangle(cornerRadius: 12).fill(Obsidian.surfaceElevated)
            }
            .frame(height: showOthers ? 120 : 190)
            .clipShape(RoundedRectangle(cornerRadius: 12))
            .accessibilityHidden(true)

            Text(verbatim: product.name)
                .font(.app(.title3, .bold))
                .foregroundStyle(Obsidian.textPrimary)
                .multilineTextAlignment(.center)
                .padding(.top, 12)
            Text(verbatim: product.marketPriceEurCents.map(formatEuro) ?? tr("sans prix"))
                .font(.app(size: 28, .bold))
                .monospacedDigit()
                .foregroundStyle(Obsidian.textPrimary)
                .padding(.top, 6)
            ConfidenceLine(confidence: product.priceConfidence)
            if candidate.confidence < sureScanConfidence {
                Text("À vérifier : ce produit ressemble à d'autres.")
                    .font(.app(.footnote, .semibold))
                    .foregroundStyle(Obsidian.accent)
                    .multilineTextAlignment(.center)
                    .padding(.top, 6)
            }
            if candidates.count > 1 {
                Button { showOthers.toggle() } label: {
                    Text("Pas le bon produit ?")
                        .font(.app(.subheadline, .semibold))
                        .foregroundStyle(Obsidian.textSecondary)
                        .padding(.vertical, 8)
                }
                .buttonStyle(.plain)
                .padding(.top, 6)
            }
            if showOthers {
                VStack(spacing: 6) {
                    ForEach(candidates.indices.filter { $0 != chosen }.prefix(4), id: \.self) { index in
                        let other = candidates[index].product
                        ScanAlternativeRow(
                            title: other.name,
                            subtitle: other.marketPriceEurCents.map(formatEuro) ?? tr("sans prix"),
                            imageUrl: sealedImageUrl(other.id)
                        ) {
                            chosen = index
                            showOthers = false
                        }
                    }
                }
            }
            HStack(spacing: 10) {
                Button(action: onRescan) {
                    Label("Re-scanner", systemImage: "arrow.clockwise")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(GhostButtonStyle())
                Button {
                    onOpenSealed(product.id)
                } label: {
                    Text("Voir la fiche")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(GhostButtonStyle())
            }
            .padding(.top, 12)
        }
    }
}
