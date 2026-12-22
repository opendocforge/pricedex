import SwiftUI

/// Accueil « Classeur » : la page en cours, avec ses cases vides à remplir.
struct ClasseurHome: View {
    let data: HomeData
    let actions: HomeActions
    @State private var openSetId: String?

    var body: some View {
        let open = data.binders.first { $0.id == openSetId } ?? data.binders.first
        ScrollView {
            VStack(spacing: 0) {
                HomeHeader()
                value
                if !data.history.isEmpty { RangeRow(selected: data.range, onSelect: actions.onRange) }
                HomeNotices(counts: data.counts).padding(.horizontal, 20).padding(.top, 4).padding(.bottom, 16)
                if let open {
                    BinderSpread(
                        binders: data.binders, selected: open,
                        onSelect: { openSetId = $0.id }, onOpenCard: actions.onOpenCard
                    )
                    .padding(.top, 4)
                } else {
                    EmptyCollection().padding(20)
                }
                HomeFooter(data: data).padding(.horizontal, 20).padding(.top, 28)
            }
            .padding(.bottom, 24)
        }
    }

    private var value: some View {
        HStack(alignment: .top) {
            VStack(alignment: .leading, spacing: 0) {
                Text(verbatim: data.total)
                    .font(.app(size: 34, .bold)).monospacedDigit()
                    .foregroundStyle(Obsidian.textPrimary)
                    .minimumScaleFactor(0.7)
                Text(verbatim: data.changeText)
                    .font(.app(.headline)).monospacedDigit()
                    .foregroundStyle(data.changeColor)
                    .minimumScaleFactor(0.8)
            }
            .lineLimit(1)
            Spacer(minLength: 0)
            PrivacyButton()
        }
        .padding(.leading, 20)
        .padding(.trailing, 8)
        .frame(height: data.history.isEmpty ? 72 : 108, alignment: .top)
        .background(alignment: .bottom) {
            if !data.history.isEmpty {
                ValueCurve(points: data.history, description: data.curveDescription).frame(height: 52)
            }
        }
    }
}
