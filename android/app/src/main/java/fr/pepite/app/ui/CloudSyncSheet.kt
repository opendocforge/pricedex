package fr.pepite.app.ui

import androidx.compose.ui.res.stringResource
import fr.pepite.app.R
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import fr.pepite.app.CloudSession
import fr.pepite.app.CloudSyncClient
import fr.pepite.app.ui.theme.HairlineCard
import fr.pepite.app.ui.theme.ObsidianPalette
import fr.pepite.app.ui.theme.StatusPill
import kotlinx.coroutines.launch
import uniffi.pricedex_ffi.PriceDexEngine

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CloudSyncSheet(
    engine: PriceDexEngine,
    session: CloudSession,
    onSessionChange: (CloudSession) -> Unit,
    onCollectionSynced: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var serverUrl by remember(session.serverUrl) { mutableStateOf(session.serverUrl) }
    var isRegisterMode by remember { mutableStateOf(false) }
    var email by remember { mutableStateOf(session.email ?: "") }
    var password by remember { mutableStateOf("") }
    var isBusy by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var statusIsError by remember { mutableStateOf(false) }
    var showAdvancedUrl by remember { mutableStateOf(false) }
    var confirmAccountDeletion by remember { mutableStateOf(false) }
    // Bouton affiché seulement si le serveur sait envoyer l'e-mail.
    var canResetPassword by remember { mutableStateOf(false) }
    LaunchedEffect(session.serverUrl, session.isLoggedIn) {
        if (!session.isLoggedIn) canResetPassword = CloudSyncClient.canResetPassword(session.serverUrl)
    }

    if (confirmAccountDeletion) {
        AlertDialog(
            onDismissRequest = { confirmAccountDeletion = false },
            containerColor = ObsidianPalette.Surface,
            titleContentColor = ObsidianPalette.TextPrimary,
            textContentColor = ObsidianPalette.TextSecondary,
            title = { Text(stringResource(R.string.delete_account_title)) },
            text = { Text(stringResource(R.string.delete_account_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmAccountDeletion = false
                    scope.launch {
                        isBusy = true
                        statusIsError = false
                        statusMessage = context.getString(R.string.delete_account_progress)
                        val code = CloudSyncClient.deleteRemoteAccount(session)
                        // 401 : compte déjà supprimé ou session expirée ; dans les deux cas,
                        // il ne reste rien à effacer avec ce jeton.
                        if (code == 204 || code == 401) {
                            onSessionChange(CloudSyncClient.logout(context, session))
                            statusMessage = context.getString(R.string.delete_account_done)
                        } else {
                            statusIsError = true
                            statusMessage = if (code == null) {
                                context.getString(R.string.delete_account_unreachable)
                            } else {
                                context.getString(R.string.delete_account_failed, code)
                            }
                        }
                        isBusy = false
                    }
                }) { Text(stringResource(R.string.delete), color = ObsidianPalette.Danger) }
            },
            dismissButton = {
                TextButton(onClick = { confirmAccountDeletion = false }) {
                    Text(stringResource(R.string.cancel), color = ObsidianPalette.TextSecondary)
                }
            }
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = ObsidianPalette.Surface,
        contentColor = ObsidianPalette.TextPrimary,
        dragHandle = { BottomSheetDefaults.DragHandle(color = ObsidianPalette.Border) }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = if (session.isLoggedIn) Icons.Rounded.CloudDone else Icons.Rounded.CloudOff,
                        contentDescription = null,
                        tint = if (session.isLoggedIn) ObsidianPalette.Gain else ObsidianPalette.Accent
                    )
                    Column {
                        Text(
                            text = stringResource(R.string.cloud_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = ObsidianPalette.TextPrimary
                        )
                        Text(
                            text = stringResource(R.string.cloud_subtitle),
                            style = MaterialTheme.typography.labelSmall,
                            color = ObsidianPalette.TextMuted
                        )
                    }
                }
                StatusPill(
                    text = stringResource(if (session.isLoggedIn) R.string.cloud_state_signed_in else R.string.cloud_state_signed_out),
                    textColor = if (session.isLoggedIn) ObsidianPalette.Gain else ObsidianPalette.TextSecondary,
                    backgroundColor = if (session.isLoggedIn) ObsidianPalette.GainTint else ObsidianPalette.SurfaceElevated
                )
            }

            if (session.isLoggedIn) {
                HairlineCard(
                    backgroundColor = ObsidianPalette.SurfaceElevated,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = session.email ?: "",
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = ObsidianPalette.TextPrimary
                        )
                        Text(
                            text = session.lastSyncLabel?.let { stringResource(R.string.cloud_last_sync, it) }
                                ?: stringResource(R.string.cloud_never_synced),
                            style = MaterialTheme.typography.bodySmall,
                            color = ObsidianPalette.TextSecondary
                        )
                    }
                }

                Button(
                    onClick = {
                        scope.launch {
                            isBusy = true
                            statusIsError = false
                            statusMessage = context.getString(R.string.cloud_syncing)
                            val out = CloudSyncClient.syncCollection(context, engine, session)
                            onSessionChange(out.session)
                            statusIsError = !out.ok
                            statusMessage = out.message
                            if (out.ok) onCollectionSynced()
                            isBusy = false
                        }
                    },
                    enabled = !isBusy,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ObsidianPalette.Accent,
                        contentColor = ObsidianPalette.Background
                    )
                ) {
                    if (isBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = ObsidianPalette.Background
                        )
                        Spacer(Modifier.width(10.dp))
                    } else {
                        Icon(Icons.Rounded.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(stringResource(R.string.sync_collection), fontWeight = FontWeight.SemiBold)
                }

                OutlinedButton(
                    onClick = {
                        // Révoque aussi le jeton côté serveur (sans bloquer si le serveur dort).
                        scope.launch { CloudSyncClient.revokeRemote(session) }
                        val cleared = CloudSyncClient.logout(context, session)
                        onSessionChange(cleared)
                        statusMessage = context.getString(R.string.cloud_signed_out_msg)
                        statusIsError = false
                    },
                    enabled = !isBusy,
                    modifier = Modifier.fillMaxWidth().height(44.dp),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, ObsidianPalette.Border)
                ) {
                    Text(stringResource(R.string.sign_out), color = ObsidianPalette.TextSecondary)
                }

                TextButton(
                    onClick = {
                        scope.launch {
                            isBusy = true
                            statusIsError = false
                            statusMessage = context.getString(R.string.export_account_progress)
                            val result = CloudSyncClient.exportRemoteAccount(session)
                            if (result != null && result.first == 200) {
                                runCatching {
                                    val dir = java.io.File(context.cacheDir, "exports").apply { mkdirs() }
                                    val file = java.io.File(dir, "pepite-compte.json").apply { writeText(result.second, Charsets.UTF_8) }
                                    val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                                    val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                        type = "application/json"
                                        putExtra(android.content.Intent.EXTRA_STREAM, uri)
                                        addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(android.content.Intent.createChooser(send, context.getString(R.string.export_account)))
                                }.onSuccess {
                                    statusMessage = context.getString(R.string.export_account_done)
                                }.onFailure {
                                    statusIsError = true
                                    statusMessage = context.getString(R.string.export_account_failed, -1)
                                }
                            } else {
                                statusIsError = true
                                statusMessage = if (result == null) {
                                    context.getString(R.string.delete_account_unreachable)
                                } else {
                                    context.getString(R.string.export_account_failed, result.first)
                                }
                            }
                            isBusy = false
                        }
                    },
                    enabled = !isBusy,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(R.string.export_account), color = ObsidianPalette.TextSecondary)
                }

                TextButton(
                    onClick = { confirmAccountDeletion = true },
                    enabled = !isBusy,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(R.string.delete_account), color = ObsidianPalette.Danger)
                }
            } else {
                // Sélecteur Connexion / Créer un compte
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(ObsidianPalette.SurfaceElevated, RoundedCornerShape(10.dp))
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    listOf(false to stringResource(R.string.cloud_tab_sign_in), true to stringResource(R.string.cloud_tab_register)).forEach { (reg, label) ->
                        val active = isRegisterMode == reg
                        Surface(
                            onClick = { isRegisterMode = reg },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp),
                            color = if (active) ObsidianPalette.Surface else Color.Transparent,
                            border = if (active) BorderStroke(1.dp, ObsidianPalette.Border) else null
                        ) {
                            Box(
                                modifier = Modifier.padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (active) ObsidianPalette.TextPrimary else ObsidianPalette.TextMuted
                                )
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it },
                    label = { Text(stringResource(R.string.email)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = ObsidianPalette.Accent,
                        unfocusedBorderColor = ObsidianPalette.Border,
                        focusedTextColor = ObsidianPalette.TextPrimary,
                        unfocusedTextColor = ObsidianPalette.TextPrimary
                    )
                )

                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text(stringResource(R.string.password_min)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = ObsidianPalette.Accent,
                        unfocusedBorderColor = ObsidianPalette.Border,
                        focusedTextColor = ObsidianPalette.TextPrimary,
                        unfocusedTextColor = ObsidianPalette.TextPrimary
                    )
                )

                Button(
                    onClick = {
                        scope.launch {
                            isBusy = true
                            statusIsError = false
                            statusMessage = context.getString(R.string.cloud_connecting)
                            val auth = CloudSyncClient.authenticate(
                                context = context,
                                serverUrl = serverUrl,
                                email = email,
                                password = password,
                                isRegister = isRegisterMode
                            )
                            onSessionChange(auth.session)
                            if (auth.ok) {
                                statusMessage = context.getString(R.string.cloud_signed_in_syncing, auth.message)
                                val synced = CloudSyncClient.syncCollection(context, engine, auth.session)
                                onSessionChange(synced.session)
                                statusIsError = !synced.ok
                                statusMessage = synced.message
                                if (synced.ok) onCollectionSynced()
                            } else {
                                statusIsError = true
                                statusMessage = auth.message
                            }
                            isBusy = false
                        }
                    },
                    enabled = !isBusy && email.contains("@") && password.length >= 8,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ObsidianPalette.Accent,
                        contentColor = ObsidianPalette.Background
                    )
                ) {
                    if (isBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = ObsidianPalette.Background
                        )
                        Spacer(Modifier.width(10.dp))
                    }
                    Text(
                        text = stringResource(if (isRegisterMode) R.string.cloud_register_and_sync else R.string.cloud_sign_in_and_sync),
                        fontWeight = FontWeight.SemiBold
                    )
                }

                if (canResetPassword && !isRegisterMode) {
                    TextButton(
                        onClick = {
                            scope.launch {
                                isBusy = true
                                val (ok, message) = CloudSyncClient.requestPasswordReset(context, serverUrl, email)
                                statusIsError = !ok
                                statusMessage = message
                                isBusy = false
                            }
                        },
                        enabled = !isBusy && email.contains("@"),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.forgot_password), color = ObsidianPalette.TextSecondary)
                    }
                }
            }

            if (!statusMessage.isNullOrBlank()) {
                Text(
                    text = statusMessage ?: "",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (statusIsError) ObsidianPalette.Danger else ObsidianPalette.Gain
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = { showAdvancedUrl = !showAdvancedUrl }) {
                    Text(
                        text = stringResource(if (showAdvancedUrl) R.string.cloud_hide_server_url else R.string.cloud_server_url),
                        style = MaterialTheme.typography.labelSmall,
                        color = ObsidianPalette.TextMuted
                    )
                }
                TextButton(
                    enabled = !isBusy,
                    onClick = {
                        scope.launch {
                            isBusy = true
                            statusIsError = false
                            statusMessage = context.getString(R.string.cloud_testing_server)
                            val (ok, msg) = CloudSyncClient.checkHealth(context, serverUrl)
                            statusIsError = !ok
                            statusMessage = msg
                            isBusy = false
                        }
                    }
                ) {
                    Text(
                        text = stringResource(R.string.test_server),
                        style = MaterialTheme.typography.labelSmall,
                        color = ObsidianPalette.Accent
                    )
                }
            }

            if (showAdvancedUrl) {
                OutlinedTextField(
                    value = serverUrl,
                    onValueChange = { serverUrl = it },
                    label = { Text(stringResource(R.string.api_url)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = ObsidianPalette.Accent,
                        unfocusedBorderColor = ObsidianPalette.Border,
                        focusedTextColor = ObsidianPalette.TextPrimary,
                        unfocusedTextColor = ObsidianPalette.TextPrimary
                    )
                )
            }
        }
    }
}
