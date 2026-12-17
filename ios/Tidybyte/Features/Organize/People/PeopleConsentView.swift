import SwiftUI

/// The opt-in screen. Shown before any face is analyzed.
struct PeopleConsentView: View {
    /// Saves the choice. The caller decides where to go next.
    let onTurnOn: () -> Void
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: Spacing.lg) {
                Text("People (Beta) groups photos of the same person.")
                    .font(.title3.weight(.semibold))
                Text("Face analysis runs on this iPhone only. No face data is sent to a server or synced.")
                Text("You choose which photos belong to each person. Results can be wrong.")
                Text("You can turn off People (Beta) and delete all face data at any time in Settings.")
            }
            .font(.body)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(Spacing.lg)
        }
        .safeAreaInset(edge: .bottom) {
            ActionBarView {
                VStack(spacing: Spacing.sm) {
                    Button(action: onTurnOn) {
                        PrimaryActionLabel(title: "Turn On People (Beta)")
                    }
                    Button("Not Now") {
                        dismiss()
                    }
                    .frame(minHeight: 44)
                }
                .frame(maxWidth: .infinity)
            }
        }
        .localizedNavigationTitle("People (Beta)")
        .navigationBarTitleDisplayMode(.inline)
    }
}

/// The People (Beta) destination: consent while the feature is off, then the People home.
struct PeopleFlowView: View {
    @AppStorage(AppPreferences.Key.peopleBetaEnabled) private var isEnabled = false

    var body: some View {
        if isEnabled {
            PeopleHomeView(service: PeopleServiceFactory.shared)
        } else {
            PeopleConsentView {
                AppPreferences.savePeopleBetaEnabled(true)
                isEnabled = true
            }
        }
    }
}
