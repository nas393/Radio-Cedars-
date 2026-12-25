package com.mawja.radio

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** The same code as the website. The site checks it and hands back a key; the code itself is never in the app. */
object Lock {
    /** The switch, same as LOCKED in middleware.js. */
    private const val ON = false
    val key: String get() = Store.s("lockKey").orEmpty()
    val open: Boolean get() = !ON || key.isNotEmpty()

    /** The site said the key is no longer good (the code was changed). */
    fun expired(used: String) { if (used.isNotEmpty() && used == key) Store.setS("lockKey", "") }

    /** null = opened, otherwise the message to show. */
    suspend fun tryCode(code: String): Int? = withContext(Dispatchers.IO) {
        try {
            val c = URL(Repo.SITE + "/api/unlock").openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 8000; c.readTimeout = 10000; c.requestMethod = "POST"; c.doOutput = true
                c.setRequestProperty("User-Agent", UA); c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(JSONObject().put("code", code).toString().toByteArray()) }
                when (c.responseCode) {
                    200 -> { Store.setS("lockKey", JSONObject(c.inputStream.bufferedReader().readText()).getString("key")); withContext(Dispatchers.Main) { PlaybackService.instance?.unlocked() }; null }
                    403 -> R.string.lock_wrong
                    429 -> R.string.lock_wait
                    else -> R.string.lock_offline
                }
            } finally { c.disconnect() }
        } catch (e: Exception) { R.string.lock_offline }
    }
}

@Composable
fun LockScreen() {
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf<Int?>(null) }
    fun send() {
        if (busy || code.isBlank()) return
        busy = true; msg = null
        scope.launch { msg = Lock.tryCode(code.trim()); busy = false; if (msg == R.string.lock_wrong) code = "" }
    }
    Column(
        Modifier.fillMaxSize().background(WALNUT).safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(32.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(stringResource(R.string.app_name), fontFamily = Lalezar, fontSize = 36.sp, color = OCHRE)
        Text(stringResource(R.string.lock_enter), Modifier.padding(vertical = 16.dp), color = STONE, textAlign = TextAlign.Center)
        OutlinedTextField(
            code, { code = it.take(40) }, Modifier.widthIn(max = 320.dp).fillMaxWidth(), singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { send() }),
            colors = OutlinedTextFieldDefaults.colors(focusedTextColor = CREAM, unfocusedTextColor = CREAM)
        )
        Button({ send() }, Modifier.padding(top = 16.dp).widthIn(max = 320.dp).fillMaxWidth().height(54.dp), enabled = !busy,
            colors = ButtonDefaults.buttonColors(containerColor = OCHRE, contentColor = INK)) { Text(stringResource(R.string.lock_open), fontSize = 18.sp) }
        Text(msg?.let { stringResource(it) } ?: "", Modifier.padding(top = 16.dp).heightIn(min = 48.dp), color = OCHRE, textAlign = TextAlign.Center)
    }
}
