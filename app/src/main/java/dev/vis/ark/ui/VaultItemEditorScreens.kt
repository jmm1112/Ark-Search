@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.vis.ark.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.vis.ark.data.Vault
import dev.vis.ark.t

private val CreditCardIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "credit_card",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).addPath(
        addPathNodes(
            "M20 4H4c-1.11 0-1.99.89-1.99 2L2 18c0 1.11.89 2 2 2h16c1.11 0 2-.89 2-2V6c0-1.11-.89-2-2-2zm0 14H4v-6h16v6zm0-10H4V6h16v2z",
        ),
        fill = SolidColor(Color.Black),
    ).build()
}

internal fun addressLabels(): Map<String, String> = mapOf(
    "name" to "Full name".t,
    "organization" to "Organization".t,
    "streetAddress" to "Street address".t,
    "addressLevel2" to "City".t,
    "addressLevel1" to "State / province".t,
    "postalCode" to "Postal code".t,
    "country" to "Country (e.g. US, IT)".t,
    "tel" to "Phone".t,
    "email" to "Email".t,
)

/**
 * Full-screen Ark-styled Add / Edit payment card screen with live brand preview,
 * gradient glass hero card, rounded inputs, and pill action bar.
 */
@Composable
fun CardEditorScreen(
    card: Vault.Card?,
    onBack: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val isNew = card == null || card.guid.isBlank()
    var name by remember(card?.guid) { mutableStateOf(card?.name.orEmpty()) }
    var number by remember(card?.guid) { mutableStateOf(card?.number?.filter { it.isDigit() }.orEmpty()) }
    var month by remember(card?.guid) { mutableStateOf(card?.expMonth.orEmpty()) }
    var year by remember(card?.guid) { mutableStateOf(card?.expYear.orEmpty()) }
    var confirmDelete by remember { mutableStateOf(false) }

    val digits = number.filter { it.isDigit() }.take(19)
    val monthInt = month.toIntOrNull()
    val yearInt = year.toIntOrNull()
    val ok = digits.length in 12..19 && monthInt in 1..12 && (yearInt ?: 0) > 0
    val brand = if (digits.isNotEmpty()) Vault.brandOf(digits) else "Payment card".t
    val previewNumber = if (digits.length >= 4) "•••• ${digits.takeLast(4)}" else "New payment card".t
    val previewExp = expiry(month.takeIf { monthInt in 1..12 }, year.takeIf { (yearInt ?: 0) > 0 })
    val heroSubtitle = buildString {
        append(name.trim().ifBlank { "Stored encrypted on this device".t })
        if (previewExp.isNotBlank()) append(previewExp)
    }

    FullScreen(
        title = if (isNew) "Add card".t else "Edit card".t,
        onBack = onBack,
        handleBack = true,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    VaultEditorHeroCard(
                        iconContent = {
                            Icon(
                                CreditCardIcon,
                                contentDescription = null,
                                tint = cs.onPrimaryContainer,
                                modifier = Modifier.size(22.dp),
                            )
                        },
                        title = if (digits.length >= 4) "$brand $previewNumber" else previewNumber,
                        subtitle = heroSubtitle,
                        badgeLabel = if (digits.isNotEmpty()) brand else null,
                        monospaceTitle = digits.length >= 4,
                    )
                }

                item {
                    Surface(
                        shape = RoundedCornerShape(rd(24.dp)),
                        color = cs.surfaceContainerHigh.glassy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            OutlinedTextField(
                                value = digits,
                                onValueChange = { raw -> number = raw.filter { it.isDigit() }.take(19) },
                                label = { Text("Card number".t) },
                                leadingIcon = {
                                    Icon(
                                        CreditCardIcon,
                                        contentDescription = null,
                                        modifier = Modifier.size(20.dp),
                                    )
                                },
                                singleLine = true,
                                shape = RoundedCornerShape(rd(18.dp)),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.fillMaxWidth().testTag("card_editor_number_input"),
                            )
                            OutlinedTextField(
                                value = name,
                                onValueChange = { name = it },
                                label = { Text("Name on card".t) },
                                leadingIcon = { MIcon(Sym.Person, null) },
                                singleLine = true,
                                shape = RoundedCornerShape(rd(18.dp)),
                                modifier = Modifier.fillMaxWidth().testTag("card_editor_name_input"),
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                OutlinedTextField(
                                    value = month,
                                    onValueChange = { raw -> month = raw.filter { it.isDigit() }.take(2) },
                                    label = { Text("MM".t, maxLines = 1) },
                                    singleLine = true,
                                    shape = RoundedCornerShape(rd(18.dp)),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier.weight(1f).testTag("card_editor_month_input"),
                                )
                                OutlinedTextField(
                                    value = year,
                                    onValueChange = { raw -> year = raw.filter { it.isDigit() }.take(4) },
                                    label = { Text("YYYY".t, maxLines = 1) },
                                    singleLine = true,
                                    shape = RoundedCornerShape(rd(18.dp)),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier.weight(1f).testTag("card_editor_year_input"),
                                )
                            }
                        }
                    }
                }

                item {
                    Text(
                        "Ark asks for your fingerprint or screen lock before filling a card".t,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp),
                    )
                }

                if (!isNew && card != null) {
                    item {
                        VaultEditorDeleteButton(
                            testTag = "card_editor_delete_button",
                            onClick = { confirmDelete = true },
                        )
                    }
                }
            }

            VaultEditorBottomBar(
                saveEnabled = ok,
                saveTestTag = "card_editor_save_button",
                onCancel = onBack,
                onSave = {
                    val normalizedYear = if (year.length == 2) "20$year" else year
                    Vault.upsertCard(
                        name = name.trim(),
                        number = digits,
                        month = (monthInt ?: return@VaultEditorBottomBar).toString(),
                        year = normalizedYear,
                        guid = card?.guid?.ifBlank { null },
                    )
                    onBack()
                },
            )
        }
    }

    if (confirmDelete && !isNew && card != null) {
        VaultDeleteConfirmDialog(
            title = "Delete this card?".t,
            body = "%s •••• %s".t(card.brand, card.last4),
            onConfirm = {
                Vault.deleteCard(card.guid)
                confirmDelete = false
                onBack()
            },
            onDismiss = { confirmDelete = false },
        )
    }
}

/**
 * Full-screen Ark-styled Add / Edit address screen with live label preview,
 * gradient glass hero card, grouped contact/location cards, and pill action bar.
 */
@Composable
fun AddressEditorScreen(
    address: Vault.Address,
    onBack: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val isNew = address.guid.isBlank()
    val labels = addressLabels()
    var values by remember(address.guid) {
        mutableStateOf(labels.keys.associateWith { address[it] })
    }
    var confirmDelete by remember { mutableStateOf(false) }

    val previewAddress = remember(values, address.fields, address.guid) {
        Vault.Address(address.guid, address.fields + values)
    }
    val hasAnyValue = values.values.any { it.isNotBlank() }
    val heroTitle = if (hasAnyValue) previewAddress.label else "Save a new address".t
    val heroSubtitle = listOf(values["email"].orEmpty(), values["tel"].orEmpty())
        .filter { it.isNotBlank() }
        .joinToString(" · ")
        .ifBlank { "Stored encrypted on this device".t }

    val contactKeys = listOf("name", "organization", "tel", "email")
    val locationKeys = listOf("streetAddress", "addressLevel2", "addressLevel1", "postalCode", "country")

    FullScreen(
        title = if (isNew) "Add address".t else "Edit address".t,
        onBack = onBack,
        handleBack = true,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    VaultEditorHeroCard(
                        iconContent = {
                            MIcon(Sym.LocationOn, null, tint = cs.onPrimaryContainer)
                        },
                        title = heroTitle,
                        subtitle = heroSubtitle,
                    )
                }

                item {
                    AddressFieldGroupCard(
                        keys = contactKeys,
                        labels = labels,
                        values = values,
                        onValueChange = { k, v -> values = values + (k to v) },
                    )
                }

                item {
                    AddressFieldGroupCard(
                        keys = locationKeys,
                        labels = labels,
                        values = values,
                        onValueChange = { k, v -> values = values + (k to v) },
                    )
                }

                if (!isNew) {
                    item {
                        VaultEditorDeleteButton(
                            testTag = "address_editor_delete_button",
                            onClick = { confirmDelete = true },
                        )
                    }
                }
            }

            VaultEditorBottomBar(
                saveEnabled = hasAnyValue,
                saveTestTag = "address_editor_save_button",
                onCancel = onBack,
                onSave = {
                    val trimmed = values.mapValues { it.value.trim() }
                    Vault.upsertAddress(
                        fields = address.fields + trimmed,
                        guid = address.guid.ifBlank { null },
                    )
                    onBack()
                },
            )
        }
    }

    if (confirmDelete && !isNew) {
        VaultDeleteConfirmDialog(
            title = "Delete this address?".t,
            body = address.label,
            onConfirm = {
                Vault.deleteAddress(address.guid)
                confirmDelete = false
                onBack()
            },
            onDismiss = { confirmDelete = false },
        )
    }
}

@Composable
private fun AddressFieldGroupCard(
    keys: List<String>,
    labels: Map<String, String>,
    values: Map<String, String>,
    onValueChange: (String, String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(rd(24.dp)),
        color = cs.surfaceContainerHigh.glassy,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            keys.forEach { key ->
                val label = labels[key] ?: return@forEach
                val leadIcon = when (key) {
                    "name" -> Sym.Person
                    "streetAddress" -> Sym.LocationOn
                    "country" -> Sym.Public
                    else -> null
                }
                val keyboardType = when (key) {
                    "tel" -> KeyboardType.Phone
                    "email" -> KeyboardType.Email
                    else -> KeyboardType.Text
                }
                OutlinedTextField(
                    value = values[key].orEmpty(),
                    onValueChange = { onValueChange(key, it) },
                    label = { Text(label) },
                    leadingIcon = leadIcon?.let { sym -> { MIcon(sym, null) } },
                    singleLine = key != "streetAddress",
                    shape = RoundedCornerShape(rd(18.dp)),
                    keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
                    modifier = Modifier.fillMaxWidth().testTag("address_editor_${key}_input"),
                )
            }
        }
    }
}

@Composable
internal fun VaultEditorHeroCard(
    iconContent: @Composable () -> Unit,
    title: String,
    subtitle: String,
    badgeLabel: String? = null,
    monospaceTitle: Boolean = false,
) {
    val cs = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(rd(24.dp))
    Surface(
        shape = shape,
        color = cs.surfaceContainerHighest.glassy,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        listOf(cs.primary.copy(alpha = 0.16f), Color.Transparent),
                    ),
                ),
        ) {
            Row(
                modifier = Modifier.padding(18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Box(
                    Modifier
                        .size(46.dp)
                        .clip(MaterialShapes.Cookie6Sided.toShape())
                        .background(cs.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    iconContent()
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium.let {
                            if (monospaceTitle) it.copy(fontFamily = FontFamily.Monospace) else it
                        },
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (badgeLabel != null) {
                    Surface(
                        shape = CircleShape,
                        color = cs.primary.copy(alpha = 0.14f),
                        contentColor = cs.primary,
                    ) {
                        Text(
                            badgeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VaultEditorDeleteButton(
    testTag: String,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    OutlinedButton(
        onClick = onClick,
        shape = CircleShape,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = cs.error),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(testTag),
    ) {
        MIcon(Sym.Delete, null, Modifier.size(18.dp), tint = cs.error)
        Spacer(Modifier.width(8.dp))
        FitText("Delete".t)
    }
}

@Composable
private fun VaultEditorBottomBar(
    saveEnabled: Boolean,
    saveTestTag: String,
    onCancel: () -> Unit,
    onSave: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(cs.surface)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        OutlinedButton(
            onClick = onCancel,
            shape = CircleShape,
            modifier = Modifier.weight(0.9f).heightIn(min = 52.dp),
        ) {
            FitText("Cancel".t)
        }
        Button(
            onClick = onSave,
            enabled = saveEnabled,
            shape = CircleShape,
            modifier = Modifier.weight(1.3f).heightIn(min = 52.dp).testTag(saveTestTag),
        ) {
            MIcon(Sym.Check, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            FitText("Save".t)
        }
    }
}

@Composable
private fun VaultDeleteConfirmDialog(
    title: String,
    body: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { MIcon(Sym.Delete, null, tint = cs.error) },
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("Delete".t, color = cs.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel".t) }
        },
        properties = arkDialogProperties(),
    )
}
