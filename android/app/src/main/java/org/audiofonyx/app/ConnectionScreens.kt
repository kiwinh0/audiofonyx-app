package org.audiofonyx.app

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

/** What the person typed to sign in. Not a data class: it must never print itself. */
internal sealed interface SignInSecret {
    class Token(val value: String) : SignInSecret
    class Password(val username: String, val password: String, val code: String) : SignInSecret
}

internal val ConnectionBackground = Brush.verticalGradient(listOf(Ink, Color(0xFF122B3D), Color(0xFF0F1B2C)))

/** The welcome and connection screens keep the brand colours in either theme. */
@Composable
internal fun ConnectionTheme(active: Boolean = true, content: @Composable () -> Unit) {
    val window = LocalActivity.current?.window
    DisposableEffect(window, active) {
        val bars = window?.takeIf { active }?.let { WindowCompat.getInsetsController(it, it.decorView) }
        val lightStatus = bars?.isAppearanceLightStatusBars
        val lightNavigation = bars?.isAppearanceLightNavigationBars
        bars?.isAppearanceLightStatusBars = false
        bars?.isAppearanceLightNavigationBars = false
        onDispose {
            if (lightStatus != null) bars.isAppearanceLightStatusBars = lightStatus
            if (lightNavigation != null) bars.isAppearanceLightNavigationBars = lightNavigation
        }
    }
    MaterialTheme(
        colorScheme = if (!active) MaterialTheme.colorScheme else darkColorScheme(
            primary = Mint, onPrimary = Color(0xFF062C24),
            primaryContainer = Color(0xFF005141), onPrimaryContainer = Color(0xFFA0F5DE),
            secondaryContainer = Color(0xFF1D3B40), onSecondaryContainer = Color(0xFFAFF3E1),
            background = Ink, onBackground = Color.White,
            surface = Ink, onSurface = Color.White, onSurfaceVariant = Color(0xFFB9CCD6),
            surfaceContainer = Color(0xFF17283F), surfaceContainerHigh = Color(0xFF1C2F49),
            outline = Color(0xFF5A7089),
        ),
        typography = MaterialTheme.typography,
        shapes = MaterialTheme.shapes,
    ) {
        CompositionLocalProvider(LocalContentColor provides if (active) Color.White else LocalContentColor.current, content = content)
    }
}

@Composable
internal fun WelcomeScreen(onStart: () -> Unit) = ConnectionTheme {
    Column(
        Modifier.fillMaxSize().background(ConnectionBackground).safeDrawingPadding().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            Modifier.weight(1f).widthIn(max = 480.dp).fillMaxWidth().verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        ) {
            Surface(shape = MaterialTheme.shapes.extraLarge, color = Color.Transparent) {
                Image(painterResource(R.drawable.audiofonyx_wave), null,
                    Modifier.background(Brush.linearGradient(listOf(Color(0xFF1B2C49), Lagoon))).padding(12.dp).size(112.dp))
            }
            Text("AudioFonyx", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge)
            Text(stringResource(R.string.welcome_tagline), color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
            Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Feature(R.drawable.ic_library, R.string.welcome_library)
                Feature(R.drawable.ic_car_download, R.string.welcome_offline)
                Feature(R.drawable.ic_car_music, R.string.welcome_car)
            }
        }
        Button(onStart, Modifier.widthIn(max = 480.dp).fillMaxWidth().padding(top = 16.dp).heightIn(min = 56.dp)) {
            Text(stringResource(R.string.welcome_start), style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
private fun Feature(icon: Int, text: Int) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Icon(painterResource(icon), null, Modifier.size(24.dp), tint = Mint)
        Text(stringResource(text), style = MaterialTheme.typography.bodyLarge)
    }
}

/** The choice between an account and a token, with the fields of each. */
@Composable
internal fun AccessFields(
    useToken: Boolean, onUseToken: (Boolean) -> Unit,
    username: String, onUsername: (String) -> Unit,
    password: TextFieldState, token: TextFieldState,
    code: String, onCode: (String) -> Unit, needsCode: Boolean,
    enabled: Boolean,
) {
    SectionHeading(stringResource(R.string.connect_method))
    BinaryChoice(stringResource(R.string.connect_method_user), stringResource(R.string.connect_method_token),
        useToken, enabled, onUseToken)
    if (useToken) {
        OutlinedSecureTextField(
            state = token, enabled = enabled,
            label = { Text(stringResource(R.string.connect_api_token)) },
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        )
        Notice(stringResource(R.string.connect_token_help))
        return
    }
    OutlinedTextField(
        value = username, onValueChange = onUsername, enabled = enabled, singleLine = true,
        label = { Text(stringResource(R.string.connect_username)) },
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp).semantics { contentType = ContentType.Username },
    )
    PasswordField(password, stringResource(R.string.connect_password), enabled)
    if (needsCode) CodeField(code, enabled, onCode)
    Text(stringResource(R.string.connect_password_note), Modifier.fillMaxWidth().padding(top = 8.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
}

@Composable
internal fun PasswordField(state: TextFieldState, label: String, enabled: Boolean = true, fresh: Boolean = false) {
    var visible by remember { mutableStateOf(false) }
    OutlinedSecureTextField(
        state = state, enabled = enabled,
        label = { Text(label) },
        textObfuscationMode = if (visible) TextObfuscationMode.Visible else TextObfuscationMode.RevealLastTyped,
        trailingIcon = {
            IconButton(onClick = { visible = !visible }) {
                Icon(painterResource(if (visible) R.drawable.ic_eye_off else R.drawable.ic_eye),
                    stringResource(if (visible) R.string.connect_hide_password else R.string.connect_show_password))
            }
        },
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp).semantics {
            contentType = if (fresh) ContentType.NewPassword else ContentType.Password
        },
    )
}

@Composable
internal fun CodeField(code: String, enabled: Boolean, change: (String) -> Unit) = OutlinedTextField(
    value = code, onValueChange = { change(it.filter(Char::isDigit).take(8)) }, enabled = enabled, singleLine = true,
    label = { Text(stringResource(R.string.connect_code)) },
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
)
