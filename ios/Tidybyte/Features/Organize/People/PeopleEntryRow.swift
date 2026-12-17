import SwiftUI

/// The People (Beta) row for the Organize screen. Wrap it in a `NavigationLink`
/// to `PeopleFlowView`. The row reads no face data while the feature is off.
struct PeopleEntryRow: View {
    @AppStorage(AppPreferences.Key.peopleBetaEnabled) private var isEnabled = false
    @State private var status: PeopleStatus?

    var body: some View {
        VStack(alignment: .leading, spacing: Spacing.xs) {
            Text("People (Beta)")
            Text(verbatim: stateLine)
                .font(.footnote)
                .foregroundStyle(Color.footnoteText)
        }
        .task(id: isEnabled) {
            status = isEnabled ? await PeopleServiceFactory.shared.status() : nil
        }
    }

    private var stateLine: String {
        guard isEnabled else { return L10n.string("Off") }
        guard let status, status.photosScanned > 0 else { return L10n.string("Not scanned yet.") }
        return L10n.format("%lld faces found", status.faces)
    }
}
