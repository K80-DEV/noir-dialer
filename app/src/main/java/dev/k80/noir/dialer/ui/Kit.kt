package dev.k80.noir.dialer.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.telephony.PhoneNumberUtils
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.k80.noir.dialer.R
import java.util.Locale

// The parts that every page is built from, so that they all look and behave alike.

/** A number the way it is written in the user's country. Codes and short numbers stay as they are. */
fun pretty(number: String): String =
    if (number.any { it !in "+0123456789" }) number else PhoneNumberUtils.formatNumber(number, Locale.getDefault().country) ?: number

/** The name of a page, and what can be done with the whole of it. */
@Composable
internal fun PageTitle(text: String, back: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) =
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = if (back == null) 20.dp else 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (back != null) IconButton(back) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back)) }
        Text(text, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
        actions()
    }

@Composable
internal fun SearchBox(text: String, hint: Int, onText: (String) -> Unit) = TextField(
    text, onText, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), placeholder = { Text(stringResource(hint)) }, singleLine = true, shape = CircleShape,
    leadingIcon = { Icon(painterResource(R.drawable.ic_search), null) },
    trailingIcon = if (text.isEmpty()) null else ({ TextButton({ onText("") }) { Text(stringResource(R.string.clear)) } }),
    colors = TextFieldDefaults.colors(focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant, unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent),
)

/** What stands in an empty list. */
@Composable
internal fun Nothing(icon: Int, text: Int) = Column(Modifier.fillMaxWidth().padding(32.dp, 64.dp), Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally) {
    Icon(painterResource(icon), null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.outline)
    Text(stringResource(text), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
}

/** A small heading between the rows of a list. */
@Composable
internal fun Heading(text: String) = Text(text, Modifier.padding(start = 20.dp, top = 16.dp, bottom = 4.dp).semantics { heading() }, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)

private val photos = LruCache<String, Bitmap>(100)

/** The picture of a contact, or the first letters of the name. Numbers without a name get a figure. */
@Composable
internal fun Avatar(name: String, photo: String? = null, size: Dp = 44.dp, icon: Int = R.drawable.ic_person) {
    val context = LocalContext.current
    val picture by loaded(photo?.let(photos::get), photo) {
        photo?.let { place -> photos[place] ?: runCatching { context.contentResolver.openInputStream(Uri.parse(place))?.use(BitmapFactory::decodeStream) }.getOrNull()?.also { photos.put(place, it) } }
    }
    Box(Modifier.size(size).clip(CircleShape).background(lerp(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.primary, 0.18f)), Alignment.Center) {
        val letters = initials(name)
        picture?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            ?: if (letters.isEmpty()) Icon(painterResource(icon), null, Modifier.size(size / 2), tint = MaterialTheme.colorScheme.onPrimaryContainer)
            else Text(letters, color = MaterialTheme.colorScheme.onPrimaryContainer, fontSize = (size.value * 0.36f).sp, style = MaterialTheme.typography.titleMedium)
    }
}

internal fun initials(name: String): String {
    val words = name.split(' ', ',').filter { it.isNotEmpty() && Character.isLetter(it.codePointAt(0)) }
    fun first(word: String) = String(Character.toChars(word.codePointAt(0))).uppercase()
    return when (words.size) { 0 -> ""; 1 -> first(words[0]); else -> first(words.first()) + first(words.last()) }
}
