package com.mangalume.reader.ui.screens

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mangalume.reader.R
import com.mangalume.reader.lang.LANGUAGE_ALL
import com.mangalume.reader.lang.LANGUAGE_EN
import com.mangalume.reader.lang.LANGUAGE_RU
import com.mangalume.reader.lang.LanguagePreferences
import com.mangalume.reader.lang.PREFS_NAME
import com.mangalume.reader.lang.normalizeSearchLanguage
import com.mangalume.reader.ui.components.MlSegmented
import com.mangalume.reader.ui.theme.Ml

/**
 * First-run screen. [onLanguageChange] is an optional hook for the app shell: AppRoot currently calls
 * `OnboardingScreen(onStart = ...)`, and the selected language is always persisted to "mangalume_prefs"
 * here (search_language, default "ru"). Once the shell wires `onLanguageChange = { vm.setLanguageFilter(...) }`,
 * the Sources screen language filter will follow the onboarding choice immediately as well.
 */
@Composable
fun OnboardingScreen(
    onStart: (Boolean) -> Unit,
    onLanguageChange: (String) -> Unit = {},
) {
    var adult by rememberSaveable { mutableStateOf(false) }
    var confirmAdult by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val prefs = remember(context) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }
    var language by rememberSaveable { mutableStateOf(LanguagePreferences.searchSettings(prefs).language) }
    val selectLanguage: (String) -> Unit = { code ->
        val normalized = normalizeSearchLanguage(code)
        LanguagePreferences.setSearchLanguage(prefs, normalized)
        language = normalized
        onLanguageChange(normalized)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF1B1233), Color(0xFF0E0B1A), Ml.Ink)))
    ) {
        // Decorative glows (pure Compose gradients, no images).
        Box(
            Modifier
                .size(340.dp)
                .offset(x = 170.dp, y = (-90).dp)
                .clip(CircleShape)
                .background(Brush.radialGradient(listOf(Ml.Lavender.copy(alpha = 0.38f), Color.Transparent)))
        )
        Box(
            Modifier
                .size(280.dp)
                .offset(x = (-110).dp, y = 430.dp)
                .clip(CircleShape)
                .background(Brush.radialGradient(listOf(Ml.Amber.copy(alpha = 0.20f), Color.Transparent)))
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 24.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(18.dp))
            Box(
                modifier = Modifier
                    .size(106.dp)
                    .clip(RoundedCornerShape(32.dp))
                    .background(Brush.linearGradient(listOf(Color(0xFF2B2056), Color(0xFF15131E))))
                    .border(1.dp, Ml.Lavender.copy(alpha = 0.38f), RoundedCornerShape(32.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = painterResource(R.drawable.ic_launcher),
                    contentDescription = "MangaLume",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(82.dp).clip(RoundedCornerShape(22.dp)),
                )
            }
            Spacer(Modifier.height(22.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = "Manga",
                    style = MaterialTheme.typography.displayMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Text(
                    text = "Lume",
                    style = MaterialTheme.typography.displayMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Spacer(Modifier.height(12.dp))
            Text(
                text = "Библиотека, которая не тормозит.\nПоиск, который действительно фильтрует.",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Normal,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                lineHeight = 23.sp,
            )

            Spacer(Modifier.height(26.dp))
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                FeatureRow(
                    icon = Icons.Rounded.Explore,
                    tint = Ml.Lavender,
                    title = "Все источники в одном поиске",
                    text = "Манга, манхва и маньхуа ищутся параллельно — с честным прогрессом по каждому источнику.",
                )
                FeatureRow(
                    icon = Icons.Rounded.Tune,
                    tint = Ml.Amber,
                    title = "Умные фильтры без обмана",
                    text = "Жанры, статус, тип, рейтинг и год. Каждый результат проверяется ядром на соответствие фильтру.",
                )
                FeatureRow(
                    icon = Icons.Rounded.DownloadDone,
                    tint = Ml.Mint,
                    title = "Чтение без интернета",
                    text = "Скачивайте главы, продолжайте с места остановки и выбирайте режим под формат тайтла.",
                )
            }

            // Content language: Russian-first by default; persisted to "mangalume_prefs" (search_language).
            Spacer(Modifier.height(20.dp))
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(Ml.Lavender.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Language,
                                contentDescription = null,
                                tint = Ml.Lavender,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(
                                text = "Что искать?",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "Русские источники уже включены — начнём с них. Язык можно изменить в настройках.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    MlSegmented(
                        options = listOf("Русский", "English", "Всё"),
                        selectedIndex = when (language) {
                            LANGUAGE_EN -> 1
                            LANGUAGE_ALL -> 2
                            else -> 0
                        },
                        onSelect = { index ->
                            selectLanguage(
                                when (index) {
                                    1 -> LANGUAGE_EN
                                    2 -> LANGUAGE_ALL
                                    else -> LANGUAGE_RU
                                }
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (language != LANGUAGE_RU) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = if (language == LANGUAGE_ALL) {
                                "В поиске будут участвовать источники всех языков, русские — первыми."
                            } else {
                                "Чтобы искать на английском, включите английские источники в разделе «Настройки → Источники»."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            Spacer(Modifier.height(20.dp))
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(Ml.Rose.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = Ml.Rose,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        Text(
                            text = "Мне 18+",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "Показывать взрослые источники и рейтинг 18+",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = adult,
                        onCheckedChange = { checked -> if (checked) confirmAdult = true else adult = false },
                    )
                }
            }

            Spacer(Modifier.height(22.dp))
            Button(
                onClick = { onStart(adult) },
                modifier = Modifier.fillMaxWidth().height(58.dp),
                shape = RoundedCornerShape(22.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                contentPadding = PaddingValues(horizontal = 24.dp),
            ) {
                Text("Начать", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(8.dp))
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(Modifier.height(12.dp))
            Text(
                text = "Контент 18+ скрыт, пока вы не включите его. Выбор можно изменить в настройках.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(12.dp))
        }
    }

    if (confirmAdult) {
        AlertDialog(
            onDismissRequest = { confirmAdult = false },
            title = { Text("Включить контент 18+?") },
            text = { Text("Взрослые источники и рейтинг 18+ будут доступны только совершеннолетним. Подтвердите, что вам исполнилось 18 лет.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmAdult = false
                    adult = true
                }) { Text("Мне 18+") }
            },
            dismissButton = {
                TextButton(onClick = { confirmAdult = false }) { Text("Отмена") }
            },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(28.dp),
        )
    }
}

@Composable
private fun FeatureRow(
    icon: ImageVector,
    tint: Color,
    title: String,
    text: String,
) {
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.82f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(tint.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(22.dp),
                )
            }
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}
