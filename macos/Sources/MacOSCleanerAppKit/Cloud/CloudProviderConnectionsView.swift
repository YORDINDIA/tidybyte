import MacOSCleanerCore
import SwiftUI

struct CloudProviderConnectionsView: View {
    @State private var service = CloudOAuthService()
    @State private var accounts: [CloudProvider: CloudAccount] = [:]
    @State private var busyProvider: CloudProvider?
    @State private var hasLoadedAccounts = false
    @State private var errorMessage: String?
    @AppStorage("cloud.clientID.dropbox") private var dropboxClientID = ""
    @AppStorage("cloud.clientID.googleDrive") private var googleDriveClientID = ""
    @AppStorage("cloud.clientID.oneDrive") private var oneDriveClientID = ""
    @AppStorage("cloud.clientID.box") private var boxClientID = ""

    var body: some View {
        VStack(alignment: .leading, spacing: Spacing.elementNormal) {
            Text(String(localized: "Cloud provider connections"))
                .font(.headline)
            Text(String(localized: "Connect a provider with OAuth to review account usage alongside mounted cloud folders."))
                .font(.callout)
                .foregroundStyle(.secondary)
            Text(String(localized: "Create a native app with the callback URL tidybyte://oauth/callback, then enter its client ID."))
                .font(.caption)
                .foregroundStyle(.secondary)
            ForEach(CloudProvider.allCases) { provider in
                providerRow(provider)
                    .disabled(!hasLoadedAccounts || busyProvider != nil)
            }
            if let errorMessage {
                Text(errorMessage)
                    .font(.callout)
                    .foregroundStyle(SemanticScale.error)
                    .textSelection(.enabled)
            }
        }
        .padding(Spacing.elementNormal)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: Radius.card))
        .overlay {
            RoundedRectangle(cornerRadius: Radius.card)
                .strokeBorder(SemanticScale.subtleBorder, lineWidth: 1)
        }
        .task { await loadCachedAccounts() }
    }

    private func providerRow(_ provider: CloudProvider) -> some View {
        VStack(alignment: .leading, spacing: Spacing.elementTight) {
            HStack(alignment: .firstTextBaseline) {
                Label(provider.title, systemImage: provider.icon)
                    .font(.headline)
                Spacer()
                if busyProvider == provider {
                    ProgressView()
                        .controlSize(.small)
                } else if accounts[provider] != nil {
                    Label(String(localized: "Connected"), systemImage: "checkmark.circle.fill")
                        .font(.caption)
                        .foregroundStyle(SemanticScale.success)
                }
            }
            if let account = accounts[provider] {
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(account.displayName)
                        if let email = account.email {
                            Text(email)
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                    }
                    Spacer()
                    if let usage = account.usageSummary {
                        Text(usage)
                            .font(.caption.monospacedDigit())
                            .foregroundStyle(.secondary)
                    }
                    Button(String(localized: "Refresh")) { refresh(provider) }
                        .buttonStyle(.bordered)
                    Button(String(localized: "Disconnect"), role: .destructive) { disconnect(provider) }
                        .buttonStyle(.bordered)
                }
            } else {
                TextField(String(localized: "OAuth client ID"), text: clientIDBinding(for: provider))
                    .textFieldStyle(.roundedBorder)
                Button(String(localized: "Connect")) { connect(provider) }
                    .buttonStyle(.borderedProminent)
                    .disabled(clientID(for: provider).trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }
        }
        .padding(Spacing.elementNormal)
        .background(.quaternary, in: RoundedRectangle(cornerRadius: Radius.card))
    }

    private func loadCachedAccounts() async {
        guard !hasLoadedAccounts else { return }
        var cached: [CloudProvider: CloudAccount] = [:]
        for provider in CloudProvider.allCases {
            let account = await service.cachedAccount(for: provider)
            guard !Task.isCancelled else { return }
            cached[provider] = account
        }
        accounts = cached
        hasLoadedAccounts = true
    }

    private func connect(_ provider: CloudProvider) {
        guard hasLoadedAccounts, busyProvider == nil else { return }
        busyProvider = provider
        errorMessage = nil
        Task {
            do {
                let account = try await service.connect(provider: provider, clientID: clientID(for: provider))
                accounts[provider] = account
            } catch {
                errorMessage = error.localizedDescription
            }
            busyProvider = nil
        }
    }

    private func refresh(_ provider: CloudProvider) {
        guard hasLoadedAccounts, busyProvider == nil else { return }
        busyProvider = provider
        errorMessage = nil
        Task {
            do {
                accounts[provider] = try await service.account(for: provider, clientID: clientID(for: provider))
            } catch {
                errorMessage = error.localizedDescription
            }
            busyProvider = nil
        }
    }

    private func disconnect(_ provider: CloudProvider) {
        guard hasLoadedAccounts, busyProvider == nil else { return }
        busyProvider = provider
        errorMessage = nil
        Task {
            do {
                try await service.disconnect(provider)
                accounts.removeValue(forKey: provider)
            } catch {
                errorMessage = error.localizedDescription
            }
            busyProvider = nil
        }
    }

    private func clientID(for provider: CloudProvider) -> String {
        switch provider {
        case .dropbox: dropboxClientID
        case .googleDrive: googleDriveClientID
        case .oneDrive: oneDriveClientID
        case .box: boxClientID
        }
    }

    private func clientIDBinding(for provider: CloudProvider) -> Binding<String> {
        switch provider {
        case .dropbox: $dropboxClientID
        case .googleDrive: $googleDriveClientID
        case .oneDrive: $oneDriveClientID
        case .box: $boxClientID
        }
    }
}
