package com.yuno

import android.content.Intent
import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.SystemUpdateAlt
import androidx.compose.material.icons.rounded.ZoomOutMap
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.yuno.icons.SfIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings, in BitChord's chrome: a floating back button, a large title, the pill
 * search field, and inset cards of rows. The switch is theirs (the thumb stretches
 * while it is held) and a short list of choices is their sliding pill.
 *
 * What the rows set is Yuno's: playback, captions, SponsorBlock, Shorts, appearance
 * (System, Light, Dark, and liquid glass), language, notifications, about, account.
 */
enum class SettingsPage(@StringRes val titleRes: Int, val icon: ImageVector) {
    Playback(R.string.settings_playback, SfIcons.PlayCircle),
    Captions(R.string.captions_title, Icons.Rounded.ClosedCaption),
    SponsorBlock(R.string.settings_sponsorblock, SfIcons.FastForward),
    Shorts(R.string.ui_shorts, SfIcons.Shorts),
    Appearance(R.string.ui_appearance, SfIcons.Palette),
    Language(R.string.language_title, SfIcons.Language),
    Notifications(R.string.settings_notifications, SfIcons.Notifications),
    Cache(R.string.settings_cache, Icons.Rounded.Storage),
    Wellbeing(R.string.settings_wellbeing, SfIcons.Heart),
    About(R.string.settings_about, Icons.Rounded.Info),
    Account(R.string.settings_account, SfIcons.Person),
}

private const val SourceUrl = "https://github.com/danielkanan/Yuno"


@Composable
fun SettingsScreen(
    player: PlayerState,
    section: SettingsPage?,
    query: String,
    onQuery: (String) -> Unit,
    onOpenSection: (SettingsPage) -> Unit,
    onSignIn: () -> Unit,
    onSignedOut: () -> Unit,
    contentPadding: PaddingValues,
) {
    val c = MaterialTheme.colorScheme
    val scroll = rememberSaveable(saver = ScrollState.Saver) { ScrollState(0) }
    var firstSearch by remember { mutableStateOf(true) }
    LaunchedEffect(query) {
        if (section != null) return@LaunchedEffect
        if (firstSearch) firstSearch = false else scroll.scrollTo(0)
    }
    val ime = WindowInsets.ime.asPaddingValues().calculateBottomPadding()

    MaterialTheme(colorScheme = c, typography = BitChordTypography, shapes = MaterialTheme.shapes) {
        CompositionLocalProvider(LocalTextStyle provides MaterialTheme.typography.bodyLarge.merge(OwnDirectionText)) {
            Column(
                Modifier
                    .fillMaxSize()
                    .background(c.background)
                    .overlayTouchBlock()
                    .verticalScroll(scroll)
                    .padding(contentPadding)
                    .padding(top = topBarHeight() + TopBarContentGap, bottom = ime + 24.dp),
            ) {
                SettingsPageTitle(stringResource(section?.titleRes ?: R.string.settings_title))
                if (section == null) {
                    MainPage(player, query, onQuery, onOpenSection)
                } else {
                    PageBody(section, player, onSignIn, onSignedOut)
                }
                Spacer(Modifier.height(32.dp))
            }
        }
    }
}

@Composable
private fun MainPage(
    player: PlayerState,
    query: String,
    onQuery: (String) -> Unit,
    onOpen: (SettingsPage) -> Unit,
) {
    val search = SettingsSearch(query)
    val searching = query.isNotBlank()
    SearchField(
        query = query,
        onQueryChange = onQuery,
        onSubmit = {},
        placeholder = stringResource(R.string.settings_search),
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 4.dp),
    )
    AccountRow(search, onOpen)
    if (!searching) {
        SettingsGroup {
            SettingsPage.entries.filter { it != SettingsPage.Account }.forEachIndexed { index, category ->
                if (index > 0) RowDivider()
                SettingsRow(
                    icon = category.icon,
                    title = stringResource(category.titleRes),
                    onClick = { onOpen(category) },
                )
            }
        }
    }
    // A query lays the matching rows out here, on the main page.
    if (searching) {
        PlaybackBody(player, search)
        CaptionsBody(search)
        SponsorBlockBody(search)
        ShortsBody(search)
        AppearanceBody(search)
        LanguageBody(search)
        NotificationsBody(player, search)
        CacheBody(search)
        WellbeingBody(search)
        AboutBody(player, search)
    }
    if (searching && !search.anyMatch) {
        Text(
            stringResource(R.string.settings_no_results, query.trim()),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(vertical = 40.dp, horizontal = 24.dp),
        )
    }
}

@Composable
private fun PageBody(
    page: SettingsPage,
    player: PlayerState,
    onSignIn: () -> Unit,
    onSignedOut: () -> Unit,
) {
    val search = SettingsSearch("", inPage = true)
    when (page) {
        SettingsPage.Playback -> PlaybackBody(player, search)
        SettingsPage.Captions -> CaptionsBody(search)
        SettingsPage.SponsorBlock -> SponsorBlockBody(search)
        SettingsPage.Shorts -> ShortsBody(search)
        SettingsPage.Appearance -> AppearanceBody(search)
        SettingsPage.Language -> LanguageBody(search)
        SettingsPage.Notifications -> NotificationsBody(player, search)
        SettingsPage.Cache -> CacheBody(search)
        SettingsPage.Wellbeing -> WellbeingBody(search)
        SettingsPage.About -> AboutBody(player, search)
        SettingsPage.Account -> AccountBody(onSignIn, onSignedOut)
    }
}

@Composable
private fun AccountRow(search: SettingsSearch, onOpen: (SettingsPage) -> Unit) {
    val profile = Account.profile
    SearchableSettingsGroup(search) {
        val title = profile?.name ?: stringResource(R.string.ui_sign_in)
        val subtitle = profile?.handle
            ?: stringResource(if (profile != null) R.string.settings_full_sync else R.string.ui_account_pitch_title)
        row(title, subtitle, stringResource(R.string.settings_account), "google", "sign") {
            SettingsRow(
                icon = if (profile == null) SfIcons.Person else null,
                iconContent = profile?.let { p ->
                    { ChannelAvatar(p.avatar, p.name, size = 22) }
                },
                title = title,
                subtitle = subtitle,
                onClick = { onOpen(SettingsPage.Account) },
            )
        }
    }
}

@Composable
private fun PlaybackBody(player: PlayerState, search: SettingsSearch) {
    val pipSupported = LocalPictureInPicture.current?.supported != false
    SearchableSettingsGroup(search, header = stringResource(R.string.settings_playback)) {
        val seekTitle = stringResource(R.string.settings_seek_step_title)
        val seekLine = stringResource(R.string.settings_seek_step_line)
        row(seekTitle, seekLine, "seconds", "double tap") {
            ChoiceRow(
                seekIcon(forward = true),
                seekTitle,
                seekLine,
                SeekStep.choices.map { stringResource(R.string.settings_seconds_short, it.toString()) },
                SeekStep.choices.indexOf(SeekStep.seconds).coerceAtLeast(0),
            ) { SeekStep.set(SeekStep.choices[it]) }
        }
        val chaptersTitle = stringResource(R.string.settings_chapters_open_title)
        val chaptersLine = stringResource(R.string.settings_chapters_open_line)
        row(chaptersTitle, chaptersLine) {
            ToggleRow(Icons.AutoMirrored.Rounded.FormatListBulleted, chaptersTitle, chaptersLine, ChaptersStayOpen.on) {
                ChaptersStayOpen.set(it)
            }
        }
        if (pipSupported) {
            val pipTitle = stringResource(R.string.settings_auto_pip_title)
            val pipLine = stringResource(R.string.settings_auto_pip_line)
            row(pipTitle, pipLine, "picture") {
                ToggleRow(Icons.Rounded.PictureInPictureAlt, pipTitle, pipLine, AutoPip.on) { AutoPip.set(it) }
            }
        }
        val speedTitle = stringResource(R.string.settings_speed_remember_title)
        val speedLine = if (PlaybackSpeed.remember) {
            stringResource(R.string.settings_speed_remember_on, PlaybackSpeed.label(PlaybackSpeed.saved))
        } else {
            stringResource(R.string.settings_speed_remember_off)
        }
        row(speedTitle, speedLine, stringResource(R.string.settings_speed_keep)) {
            ToggleRow(Icons.Rounded.Speed, speedTitle, speedLine, PlaybackSpeed.remember) {
                if (it != PlaybackSpeed.remember) player.toggleRememberSpeed()
            }
        }
        val musicTitle = stringResource(R.string.settings_music_normal_title)
        val musicLine = stringResource(R.string.settings_music_normal_line)
        row(musicTitle, musicLine) {
            ToggleRow(Icons.Rounded.MusicNote, musicTitle, musicLine, PlaybackSpeed.musicAtNormal) {
                PlaybackSpeed.chooseMusicAtNormal(it)
            }
        }
        val zoomTitle = stringResource(R.string.settings_zoom_fill_title)
        val zoomLine = stringResource(if (FullscreenZoom.fill) R.string.settings_zoom_fill_on else R.string.settings_zoom_fill_off)
        row(zoomTitle, zoomLine, "pinch", "fullscreen") {
            ToggleRow(Icons.Rounded.ZoomOutMap, zoomTitle, zoomLine, FullscreenZoom.fill) { player.setZoomFillSetting(it) }
        }
    }
}

@Composable
private fun CaptionsBody(search: SettingsSearch) {
    val kept = CaptionTranslator.downloaded.filter { it != "en" }.sortedBy { CaptionNames.language(it) }
    SearchableSettingsGroup(search, header = stringResource(R.string.captions_title)) {
        row(stringResource(R.string.captions_title), "preview") {
            Box(Modifier.padding(8.dp)) { CaptionPreview() }
        }
        val showTitle = stringResource(R.string.captions_show)
        row(showTitle, captionShowLabel(CaptionSettings.show)) {
            ChoiceRow(
                Icons.Rounded.ClosedCaption,
                showTitle,
                null,
                CaptionSettings.Show.entries.map { captionShowLabel(it) },
                CaptionSettings.Show.entries.indexOf(CaptionSettings.show),
            ) { CaptionSettings.chooseShow(CaptionSettings.Show.entries[it]) }
        }
        val lookTitle = stringResource(R.string.captions_look)
        row(lookTitle) {
            ChoiceRow(
                Icons.Rounded.ClosedCaption,
                lookTitle,
                null,
                CaptionSettings.Look.entries.map { stringResource(it.labelRes) },
                CaptionSettings.Look.entries.indexOf(CaptionSettings.look),
            ) { CaptionSettings.chooseLook(CaptionSettings.Look.entries[it]) }
        }
        val sizeTitle = stringResource(R.string.captions_size)
        row(sizeTitle) {
            ChoiceRow(
                Icons.Rounded.ClosedCaption,
                sizeTitle,
                null,
                CaptionSettings.sizes.map { stringResource(it.second) },
                CaptionSettings.sizes.indexOfFirst { it.first == CaptionSettings.size }.coerceAtLeast(0),
            ) { CaptionSettings.chooseSize(CaptionSettings.sizes[it].first) }
        }
        if (kept.isNotEmpty()) {
            val keptTitle = stringResource(R.string.captions_kept_languages)
            row(keptTitle, *kept.map { CaptionNames.language(it) }.toTypedArray()) {
                Column(Modifier.padding(horizontal = ROW_INSET, vertical = 12.dp)) {
                    Text(keptTitle, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
                    Spacer(Modifier.height(10.dp))
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        kept.forEach { lang ->
                            val name = CaptionNames.language(lang)
                            Row(
                                Modifier
                                    .padding(end = 8.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(MaterialTheme.colorScheme.outline)
                                    .padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(name, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                                Box(
                                    Modifier
                                        .size(28.dp)
                                        .pressable { CaptionTranslator.delete(lang) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(SfIcons.Close, stringResource(R.string.captions_remove_language, name), tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(14.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SponsorBlockBody(search: SettingsSearch) {
    SearchableSettingsGroup(
        search,
        header = stringResource(R.string.settings_sponsorblock),
        footer = stringResource(R.string.ui_sponsorblock_credit),
    ) {
        val title = stringResource(R.string.settings_sponsorblock)
        val line = stringResource(R.string.ui_sponsorblock_line)
        row(title, line) {
            ToggleRow(SfIcons.FastForward, title, line, SponsorBlock.enabled) { SponsorBlock.updateEnabled(it) }
        }
        SponsorBlock.Category.entries.forEach { category ->
            row(category.label, category.short, "sponsorblock") {
                ChoiceRow(
                    icon = SfIcons.FastForward,
                    title = category.label,
                    subtitle = null,
                    options = SponsorBlock.Action.entries.map { it.label },
                    selectedIndex = SponsorBlock.Action.entries.indexOf(SponsorBlock.actionFor(category)).coerceAtLeast(0),
                    enabled = SponsorBlock.enabled,
                    iconContent = {
                        Box(Modifier.size(ICON_SIZE), contentAlignment = Alignment.Center) {
                            Box(Modifier.size(10.dp).clip(CircleShape).background(category.color))
                        }
                    },
                ) { SponsorBlock.setAction(category, SponsorBlock.Action.entries[it]) }
            }
        }
    }
}

@Composable
private fun ShortsBody(search: SettingsSearch) {
    val context = LocalContext.current
    SearchableSettingsGroup(search, header = stringResource(R.string.ui_shorts)) {
        val title = stringResource(R.string.ui_shorts)
        val line = stringResource(if (ShortsSetting.enabled) R.string.ui_shorts_on_line else R.string.ui_shorts_off_line)
        row(title, line) {
            ToggleRow(SfIcons.Shorts, title, line, ShortsSetting.enabled) { ShortsSetting.set(context, it) }
        }
    }
}

@Composable
private fun AppearanceBody(search: SettingsSearch) {
    SearchableSettingsGroup(search, header = stringResource(R.string.ui_appearance)) {
        val modeTitle = stringResource(R.string.settings_mode)
        row(modeTitle, stringResource(R.string.ui_mode_system), stringResource(R.string.ui_mode_light), stringResource(R.string.ui_mode_dark)) {
            ChoiceRow(
                Icons.Rounded.DarkMode,
                modeTitle,
                null,
                listOf("system", "light", "dark").map { modeLabel(it) },
                listOf("system", "light", "dark").indexOf(ThemeSettings.mode).coerceAtLeast(0),
            ) { ThemeSettings.chooseMode(listOf("system", "light", "dark")[it]) }
        }
        val colorTitle = stringResource(R.string.settings_channel_colors)
        val colorLine = stringResource(R.string.settings_channel_colors_line)
        row(colorTitle, colorLine) {
            ToggleRow(SfIcons.Palette, colorTitle, colorLine, ChannelColorSetting.enabled, onCheckedChange = ChannelColorSetting::set)
        }
        if (isGlassSupported()) {
            val glassTitle = stringResource(R.string.settings_liquid_glass)
            val glassLine = stringResource(R.string.settings_liquid_glass_line)
            row(glassTitle, glassLine, "blur") {
                ToggleRow(SfIcons.Appearance, glassTitle, glassLine, LiquidGlassSetting.enabled, onCheckedChange = LiquidGlassSetting::set)
            }
        }
    }
}

@Composable
private fun LanguageBody(search: SettingsSearch) {
    val context = LocalContext.current
    val chosen = AppLanguage.pickedChoice
    val options = listOf("" to phoneLanguageLabel()) + AppLanguage.choices.map { it.tag to it.name }
    if (search.inPage) {
        ChoiceGroup(
            options = options,
            selected = options.firstOrNull { it.first == chosen } ?: (chosen to ""),
            label = { it.second },
            footer = stringResource(R.string.language_line),
        ) { (tag, _) -> context.findActivity()?.let { AppLanguage.pick(it, tag) } }
        return
    }
    SearchableSettingsGroup(search, header = stringResource(R.string.language_title)) {
        options.forEach { (tag, label) ->
            row(label, stringResource(R.string.language_title)) {
                SettingsRow(
                    icon = SfIcons.Language,
                    title = label,
                    showChevron = false,
                    onClick = { context.findActivity()?.let { AppLanguage.pick(it, tag) } },
                )
            }
        }
    }
}

@Composable
private fun NotificationsBody(player: PlayerState, search: SettingsSearch) {
    val context = LocalContext.current
    val toggle = rememberBellToggle(onMessage = { player.actionMessage = it })
    val channels = remember { Bells.on.values.sortedBy { it.name?.lowercase() ?: it.id } }
    SearchableSettingsGroup(search, header = stringResource(R.string.settings_notifications)) {
        if (channels.isEmpty()) {
            row(stringResource(R.string.settings_bells_empty)) {
                Text(
                    stringResource(R.string.settings_bells_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = ROW_INSET, vertical = 14.dp),
                )
            }
        }
        channels.forEach { channel ->
            val on = Bells.isOn(channel.id)
            val name = channel.name ?: channel.id
            row(name, stringResource(R.string.settings_bell_line), "bell") {
                SettingsRow(
                    title = name,
                    subtitle = stringResource(if (on) R.string.settings_bell_line else R.string.settings_off),
                    iconContent = { ChannelAvatar(channel.avatar, name, size = 22) },
                    trailing = {
                        IosSwitch(checked = on, onCheckedChange = { toggle(channel) })
                    },
                    onClick = { toggle(channel) },
                )
            }
        }
        val systemTitle = stringResource(R.string.settings_system_notifications)
        val systemLine = stringResource(R.string.settings_system_notifications_line)
        row(systemTitle, systemLine) {
            SettingsRow(icon = Icons.Rounded.Notifications, title = systemTitle, subtitle = systemLine, onClick = {
                context.openOrSay(
                    Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName),
                ) { player.actionMessage = it }
            })
        }
    }
}

/**
 * Settings › Cache: how much the app may keep on the phone, what it holds, and a button
 * that empties it. The same shape as Flow's Cache page.
 */
@Composable
private fun CacheBody(search: SettingsSearch) {
    var reload by remember { mutableStateOf(0) }
    var clearing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(reload) { withContext(Dispatchers.IO) { MediaCache.measure() } }
    fun measureLater() {
        scope.launch {
            withContext(Dispatchers.IO) { MediaCache.measure() }
            reload++
        }
    }
    SearchableSettingsGroup(search, header = stringResource(R.string.settings_cache)) {
        val sizeTitle = "Cache size"
        val sizeLine = if (MediaCache.unlimited) "No limit" else "${cacheSizeLabel(MediaCache.limitMb)} at most, from the next start"
        row(sizeTitle, sizeLine, "cache", "size", "limit", "storage", "space") {
            ChoiceRow(
                icon = Icons.Rounded.Storage,
                title = sizeTitle,
                subtitle = sizeLine,
                options = MediaCache.choices.map { cacheSizeLabel(it) },
                selectedIndex = MediaCache.choices.indexOf(MediaCache.limitMb).coerceAtLeast(0),
            ) { MediaCache.setLimit(MediaCache.choices[it]) }
        }
        val clearTitle = "Clear cache"
        val clearLine = when {
            clearing -> "Clearing…"
            else -> MediaCache.used?.let { "${fileSize(it)} in use" } ?: "Counting what is here…"
        }
        row(clearTitle, clearLine, "clear", "empty", "space", "storage") {
            SettingsRow(
                icon = Icons.Rounded.Delete,
                title = clearTitle,
                subtitle = clearLine,
                enabled = !clearing,
                showChevron = false,
                onClick = {
                    if (!clearing) {
                        clearing = true
                        scope.launch {
                            withContext(Dispatchers.IO) { MediaCache.clear() }
                            clearing = false
                            reload++
                        }
                    }
                },
            )
        }
        val checkTitle = "Count again"
        row(checkTitle, "cache", "measure", "size") {
            SettingsRow(
                icon = Icons.Rounded.Storage,
                title = checkTitle,
                showChevron = false,
                onClick = { measureLater() },
            )
        }
    }
}

/** "500 MB", "2 GB", "No limit". */
private fun cacheSizeLabel(mb: Int): String = when {
    mb <= 0 -> "No limit"
    mb >= 1024 -> "${mb / 1024} GB"
    else -> "$mb MB"
}

/**
 * Settings › Wellbeing: watch time today, the past seven days, a daily limit and a break
 * reminder. The same shape as Flow's Wellbeing page.
 */
@Composable
private fun WellbeingBody(search: SettingsSearch) {
    SearchableSettingsGroup(search, header = stringResource(R.string.settings_wellbeing)) {
        val todayTitle = "Watched today"
        val todayLine = Wellbeing.label(Wellbeing.today)
        row(todayTitle, todayLine, "watch", "time", "today", "wellbeing") {
            SettingsRow(icon = SfIcons.Clock, title = todayTitle, subtitle = todayLine, showChevron = false)
        }
        row("This week", "Sunday to Saturday", "week", "chart", "time") {
            WeekChart()
        }
        val limitTitle = "Daily limit"
        val limitLine = if (Wellbeing.limitMinutes == 0) "Off"
        else "Playback pauses after ${Wellbeing.limit(Wellbeing.limitMinutes)}"
        row(limitTitle, limitLine, "limit", "screen", "time") {
            ChoiceRow(
                icon = SfIcons.Clock,
                title = limitTitle,
                subtitle = limitLine,
                options = Wellbeing.limitChoices.map { if (it == 0) "Off" else Wellbeing.limit(it) },
                selectedIndex = Wellbeing.limitChoices.indexOf(Wellbeing.limitMinutes).coerceAtLeast(0),
            ) { Wellbeing.setLimit(Wellbeing.limitChoices[it]) }
        }
        val breakTitle = "Break reminder"
        val breakLine = if (Wellbeing.breakMinutes == 0) "Off"
        else "A reminder after ${Wellbeing.breakMinutes} minutes without a break"
        row(breakTitle, breakLine, "break", "rest", "reminder") {
            ChoiceRow(
                icon = SfIcons.Clock,
                title = breakTitle,
                subtitle = breakLine,
                options = Wellbeing.breakChoices.map { if (it == 0) "Off" else "$it min" },
                selectedIndex = Wellbeing.breakChoices.indexOf(Wellbeing.breakMinutes).coerceAtLeast(0),
            ) { Wellbeing.setBreak(Wellbeing.breakChoices[it]) }
        }
        val resetTitle = "Clear watch time"
        val resetLine = "Forgets every recorded day"
        row(resetTitle, resetLine, "clear", "reset", "delete") {
            SettingsRow(
                icon = Icons.Rounded.Delete,
                title = resetTitle,
                subtitle = resetLine,
                showChevron = false,
                onClick = { Wellbeing.reset() },
            )
        }
    }
}

/**
 * A bar for each day of this week, Sunday first. Three lines mark the height, and every line
 * is the same amount of time for all days, so equal time always draws the same height.
 * Today's bar is the bright one.
 */
@Composable
private fun WeekChart() {
    val c = MaterialTheme.colorScheme
    val week = Wellbeing.week
    val labels = Wellbeing.weekLabels()
    val slot = Wellbeing.todaySlot()
    val step = Wellbeing.chartStep().coerceAtLeast(60L)
    // A day at three lines and above fills the chart.
    val chartHeight = 72.dp
    val perSecond = chartHeight.value / (step * 3).toFloat()
    Column(Modifier.fillMaxWidth().padding(horizontal = ROW_INSET, vertical = 12.dp)) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(chartHeight)
                .drawBehind {
                    val line = 1.dp.toPx()
                    for (i in 1..3) {
                        val y = size.height - size.height * i / 3f
                        drawLine(c.outlineVariant.copy(alpha = 0.45f), Offset(0f, y), Offset(size.width, y), line)
                    }
                },
        ) {
            Row(
                modifier = Modifier.matchParentSize(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                week.forEachIndexed { index, seconds ->
                    Box(
                        Modifier
                            .weight(1f)
                            .height((seconds * perSecond).coerceAtLeast(2f).dp)
                            .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp))
                            .background(
                                c.primary.copy(
                                    alpha = when {
                                        index == slot -> 0.9f
                                        seconds > 0 -> 0.45f
                                        else -> 0.15f
                                    },
                                ),
                            ),
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            labels.forEachIndexed { index, label ->
                Text(
                    label,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (index == slot) c.onBackground else c.onSurfaceVariant,
                    maxLines = 1,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            "Each line is ${Wellbeing.stepLabel(step)}",
            style = MaterialTheme.typography.labelSmall,
            color = c.onSurfaceVariant,
        )
    }
}

/** "30 min", "1 h", "3 h", for the daily limit. */
private fun Wellbeing.limit(minutes: Int): String =
    if (minutes < 60) "$minutes min" else "${minutes / 60} h"

@Composable
private fun AboutBody(player: PlayerState, search: SettingsSearch) {
    val context = LocalContext.current
    var whatsNew by remember { mutableStateOf(false) }
    var historyReport by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val shareTitle = stringResource(R.string.settings_crash_share)
    val historyTitle = stringResource(R.string.settings_history_check_title)
    SearchableSettingsGroup(search, header = stringResource(R.string.settings_about)) {
        val versionTitle = stringResource(R.string.settings_version, BuildConfig.VERSION_NAME)
        row(versionTitle, updateStatus(), "update") {
            SettingsRow(icon = Icons.Rounded.SystemUpdateAlt, title = versionTitle, subtitle = updateStatus(), onClick = {
                if (AppUpdate.available != null) whatsNew = true else AppUpdate.checkNow()
            })
        }
        val crashTitle = stringResource(R.string.settings_crash_title)
        val crashLine = stringResource(if (CrashLog.newest > 0L) R.string.settings_crash_saved else R.string.settings_crash_none)
        row(crashTitle, crashLine) {
            SettingsRow(icon = Icons.Rounded.BugReport, title = crashTitle, subtitle = crashLine, onClick = {
                scope.launch {
                    val text = withContext(Dispatchers.IO) { CrashLog.report(context) }
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_SUBJECT, "Yuno crash report")
                        .putExtra(Intent.EXTRA_TEXT, text)
                    context.openOrSay(Intent.createChooser(send, shareTitle)) { player.actionMessage = it }
                    CrashLog.markShared()
                }
            })
        }
        val historyLine = stringResource(R.string.settings_history_check_line)
        row(historyTitle, historyLine, "history", "sync") {
            SettingsRow(icon = SfIcons.History, title = historyTitle, subtitle = historyLine, onClick = {
                scope.launch {
                    historyReport = runCatching { HistoryCheck.run() }
                        .getOrElse { str(R.string.settings_history_check_failed, it.message ?: it.javaClass.simpleName) }
                }
            })
        }
        val sourceTitle = stringResource(R.string.settings_source)
        val sourceLine = stringResource(R.string.settings_source_line)
        row(sourceTitle, sourceLine, "github") {
            SettingsRow(icon = Icons.Rounded.Code, title = sourceTitle, subtitle = sourceLine, onClick = {
                context.openOrSay(Intent(Intent.ACTION_VIEW, Uri.parse(SourceUrl))) { player.actionMessage = it }
            })
        }
    }
    if (whatsNew) AppUpdate.available?.let { WhatsNewSheet(it, onDismiss = { whatsNew = false }) }
    historyReport?.let { text ->
        val clipboard = LocalClipboardManager.current
        AlertDialog(
            onDismissRequest = { historyReport = null },
            title = { Text(historyTitle) },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    Text(text, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
                }
            },
            confirmButton = {
                TextButton(onClick = { clipboard.setText(AnnotatedString(text)) }) {
                    Text(stringResource(R.string.settings_history_check_copy))
                }
            },
            dismissButton = {
                TextButton(onClick = { historyReport = null }) {
                    Text(stringResource(R.string.settings_history_check_close))
                }
            },
        )
    }
}

@Composable
private fun AccountBody(onSignIn: () -> Unit, onSignedOut: () -> Unit) {
    val profile = Account.profile
    if (profile == null) {
        SettingsGroup(footer = stringResource(R.string.ui_account_pitch_body), topSpacing = 0.dp) {
            SettingsRow(
                icon = SfIcons.Person,
                title = stringResource(R.string.ui_sign_in_with_google),
                onClick = onSignIn,
            )
        }
        return
    }
    SettingsGroup(footer = stringResource(R.string.settings_sync_note), topSpacing = 0.dp) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ChannelAvatar(profile.avatar, profile.name, size = 52)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(profile.name, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onBackground, maxLines = 1)
                profile.handle?.let {
                    Spacer(Modifier.height(2.dp))
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                }
            }
        }
        RowDivider()
        DestructiveRow(stringResource(R.string.ui_sign_out)) {
            Account.signOut()
            onSignedOut()
        }
    }
}

@Composable
private fun ToggleRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    SettingsRow(
        icon = icon,
        title = title,
        subtitle = subtitle,
        enabled = enabled,
        trailing = { IosSwitch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled) },
        onClick = if (enabled) {{ onCheckedChange(!checked) }} else null,
    )
}

@Composable
private fun ChoiceRow(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    options: List<String>,
    selectedIndex: Int,
    enabled: Boolean = true,
    iconContent: (@Composable () -> Unit)? = null,
    onSelect: (Int) -> Unit,
) {
    SettingsRow(icon = icon, title = title, subtitle = subtitle, enabled = enabled, iconContent = iconContent)
    SegmentedControl(
        options = options,
        selectedIndex = selectedIndex,
        onSelect = onSelect,
        enabled = enabled,
        modifier = Modifier.padding(start = ROW_INSET, end = ROW_INSET, bottom = 14.dp),
    )
}

@Composable
private fun captionShowLabel(show: CaptionSettings.Show): String = when (show) {
    CaptionSettings.Show.Never -> stringResource(R.string.captions_show_never)
    CaptionSettings.Show.Always -> stringResource(R.string.captions_show_always)
    CaptionSettings.Show.Foreign -> stringResource(R.string.captions_show_foreign, CaptionNames.language(CaptionSettings.appLanguage))
}

@Composable
private fun modeLabel(mode: String): String = when (mode) {
    "light" -> stringResource(R.string.ui_mode_light)
    "dark" -> stringResource(R.string.ui_mode_dark)
    else -> stringResource(R.string.ui_mode_system)
}

@Composable
private fun phoneLanguageLabel(): String {
    val phone = AppLanguage.phoneLocale
    val name = AppLanguage.choices.firstOrNull { java.util.Locale.forLanguageTag(it.tag).language == phone.language }?.name
        ?: phone.getDisplayLanguage(phone).replaceFirstChar { it.titlecase(phone) }
    return stringResource(R.string.language_phone_named, name)
}

@Composable
private fun updateStatus(): String = AppUpdate.available?.let { stringResource(R.string.settings_update_available, it.version) }
    ?: stringResource(if (AppUpdate.checking) R.string.settings_checking else R.string.settings_up_to_date)

private fun android.content.Context.openOrSay(intent: Intent, onMessage: (String) -> Unit) {
    try {
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: android.content.ActivityNotFoundException) {
        onMessage(str(R.string.settings_no_app))
    }
}

private tailrec fun android.content.Context.findActivity(): android.app.Activity? = when (this) {
    is android.app.Activity -> this
    is android.content.ContextWrapper -> baseContext.findActivity()
    else -> null
}

