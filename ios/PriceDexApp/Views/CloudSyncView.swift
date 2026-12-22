import SwiftUI

struct CloudSyncSheetView: View {
    @EnvironmentObject var store: PriceDexStore
    @Environment(\.dismiss) private var dismiss

    @State private var isRegister = false
    @State private var email = ""
    @State private var password = ""
    @State private var showServerUrl = false
    @State private var confirmAccountDeletion = false
    @State private var exportedFile: URL?

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    HStack {
                        Image(systemName: store.isCloudLoggedIn ? "checkmark.icloud.fill" : "icloud")
                            .font(.title2)
                            .foregroundStyle(store.isCloudLoggedIn ? Obsidian.gain : Obsidian.textSecondary)
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Pépite Cloud")
                                .font(.app(.headline))
                                .foregroundStyle(Obsidian.textPrimary)
                            Text("Synchro multi-appareils (Render)")
                                .font(.app(.caption))
                                .foregroundStyle(Obsidian.textMuted)
                        }
                        Spacer()
                        StatusPill(
                            text: store.isCloudLoggedIn ? tr("Connecté") : tr("Hors compte"),
                            color: store.isCloudLoggedIn ? Obsidian.gain : Obsidian.textSecondary
                        )
                    }

                    if store.isCloudLoggedIn {
                        HairlineCard {
                            Text(store.cloudEmail ?? "")
                                .font(.app(.subheadline, .semibold))
                                .foregroundStyle(Obsidian.textPrimary)
                            Text(store.cloudLastSync.map { tr("Dernière synchro : \($0)") } ?? tr("Pas encore synchronisé"))
                                .font(.app(.caption))
                                .foregroundStyle(Obsidian.textSecondary)
                        }

                        Button {
                            Task { await store.syncCloudCollection() }
                        } label: {
                            HStack {
                                if store.isCloudBusy {
                                    ProgressView().tint(Obsidian.background)
                                } else {
                                    Image(systemName: "arrow.triangle.2.circlepath")
                                }
                                Text("Synchroniser ma collection")
                            }
                            .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(PrimaryButtonStyle())
                        .disabled(store.isCloudBusy)

                        Button {
                            store.cloudLogout()
                        } label: {
                            Text("Se déconnecter").frame(maxWidth: .infinity)
                        }
                        .buttonStyle(GhostButtonStyle())
                        .disabled(store.isCloudBusy)

                        Button {
                            Task { exportedFile = await store.cloudExportAccount() }
                        } label: {
                            Text("Exporter mes données")
                                .font(.app(.subheadline))
                                .foregroundStyle(Obsidian.textSecondary)
                                .frame(maxWidth: .infinity)
                        }
                        .disabled(store.isCloudBusy)
                        .sheet(isPresented: Binding(
                            get: { exportedFile != nil },
                            set: { if !$0 { exportedFile = nil } }
                        )) {
                            if let exportedFile {
                                ShareFileSheet(url: exportedFile)
                            }
                        }

                        Button(role: .destructive) {
                            confirmAccountDeletion = true
                        } label: {
                            Text("Supprimer mon compte")
                                .font(.app(.subheadline))
                                .foregroundStyle(Obsidian.danger)
                                .frame(maxWidth: .infinity)
                        }
                        .disabled(store.isCloudBusy)
                        .alert("Supprimer le compte cloud ?", isPresented: $confirmAccountDeletion) {
                            Button("Supprimer", role: .destructive) {
                                Task { await store.cloudDeleteAccount() }
                            }
                            Button("Annuler", role: .cancel) {}
                        } message: {
                            Text("Le compte, la collection en ligne et toutes les sessions ouvertes seront effacés du serveur. La collection de ce téléphone est conservée.")
                        }
                    } else {
                        Picker("Mode", selection: $isRegister) {
                            Text("Connexion").tag(false)
                            Text("Créer un compte").tag(true)
                        }
                        .pickerStyle(.segmented)

                        HairlineCard {
                            TextField("Email", text: $email)
                                .keyboardType(.emailAddress)
                                .textInputAutocapitalization(.never)
                                .autocorrectionDisabled()
                                .foregroundStyle(Obsidian.textPrimary)
                            Divider().overlay(Obsidian.border)
                            SecureField("Mot de passe (8 car. min)", text: $password)
                                .foregroundStyle(Obsidian.textPrimary)
                        }

                        Button {
                            Task {
                                await store.cloudAuthenticate(email: email, password: password, isRegister: isRegister)
                            }
                        } label: {
                            HStack {
                                if store.isCloudBusy {
                                    ProgressView().tint(Obsidian.background)
                                }
                                Text(isRegister ? "Créer le compte & synchroniser" : "Se connecter & synchroniser")
                            }
                            .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(PrimaryButtonStyle())
                        .disabled(store.isCloudBusy || !email.contains("@") || password.count < 8)

                        if store.canResetPassword && !isRegister {
                            Button {
                                Task { await store.requestPasswordReset(email: email) }
                            } label: {
                                Text("Mot de passe oublié ?")
                                    .font(.app(.subheadline))
                                    .foregroundStyle(Obsidian.textSecondary)
                                    .frame(maxWidth: .infinity)
                            }
                            .disabled(store.isCloudBusy || !email.contains("@"))
                        }
                    }

                    if let msg = store.cloudStatusMessage {
                        Text(msg)
                            .font(.app(.caption))
                            .foregroundStyle(Obsidian.textSecondary)
                    }

                    DisclosureGroup("URL serveur API", isExpanded: $showServerUrl) {
                        TextField("https://...", text: $store.cloudServerUrl)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                            .font(.app(.footnote))
                            .foregroundStyle(Obsidian.textPrimary)
                            .padding(10)
                            .background(Obsidian.surfaceElevated)
                            .clipShape(RoundedRectangle(cornerRadius: 8))
                    }
                    .font(.app(.caption))
                    .foregroundStyle(Obsidian.textMuted)
                }
                .padding(16)
            }
            .background(Obsidian.background)
            .navigationTitle("Compte Cloud")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Fermer") { dismiss() }
                }
            }
        }
        .task {
            if !store.isCloudLoggedIn { await store.refreshAuthFeatures() }
        }
    }
}
