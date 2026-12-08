package com.flxrs.dankchat.main

import android.annotation.SuppressLint
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebStorage
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flxrs.dankchat.chat.FullScreenSheetState
import com.flxrs.dankchat.chat.InputSheetState
import com.flxrs.dankchat.chat.emotemenu.EmoteMenuTab
import com.flxrs.dankchat.chat.emotemenu.EmoteMenuTabItem
import com.flxrs.dankchat.chat.suggestion.Suggestion
import com.flxrs.dankchat.data.UserId
import com.flxrs.dankchat.data.UserName
import com.flxrs.dankchat.data.api.ApiException
import com.flxrs.dankchat.data.repo.IgnoresRepository
import com.flxrs.dankchat.data.repo.channel.ChannelRepository
import com.flxrs.dankchat.data.repo.chat.ChatLoadingFailure
import com.flxrs.dankchat.data.repo.chat.ChatLoadingStep
import com.flxrs.dankchat.data.repo.chat.ChatRepository
import com.flxrs.dankchat.data.repo.chat.ChatRestrictionRepository
import com.flxrs.dankchat.data.repo.chat.FollowStatus
import com.flxrs.dankchat.data.repo.chat.ModerationRestriction
import com.flxrs.dankchat.data.repo.chat.UserState
import com.flxrs.dankchat.data.repo.chat.UserStateRepository
import com.flxrs.dankchat.data.repo.chat.UsersRepository
import com.flxrs.dankchat.data.repo.chat.toMergedStrings
import com.flxrs.dankchat.data.repo.command.CommandRepository
import com.flxrs.dankchat.data.repo.command.CommandResult
import com.flxrs.dankchat.data.repo.data.DataLoadingFailure
import com.flxrs.dankchat.data.repo.data.DataLoadingStep
import com.flxrs.dankchat.data.repo.data.DataRepository
import com.flxrs.dankchat.data.repo.data.DataUpdateEventMessage
import com.flxrs.dankchat.data.repo.data.toMergedStrings
import com.flxrs.dankchat.data.repo.emote.EmoteUsageRepository
import com.flxrs.dankchat.data.repo.emote.Emotes
import com.flxrs.dankchat.data.repo.sync.StreamSyncRepository
import com.flxrs.dankchat.data.state.DataLoadingState
import com.flxrs.dankchat.data.state.ImageUploadState
import com.flxrs.dankchat.data.twitch.chat.ConnectionState
import com.flxrs.dankchat.data.twitch.command.TwitchCommand
import com.flxrs.dankchat.data.twitch.emote.EmoteType
import com.flxrs.dankchat.data.twitch.message.RoomState
import com.flxrs.dankchat.data.twitch.message.SystemMessageType
import com.flxrs.dankchat.data.twitch.message.SystemMessageType.ChannelBTTVEmotesFailed
import com.flxrs.dankchat.data.twitch.message.SystemMessageType.ChannelFFZEmotesFailed
import com.flxrs.dankchat.data.twitch.message.SystemMessageType.ChannelSevenTVEmoteAdded
import com.flxrs.dankchat.data.twitch.message.SystemMessageType.ChannelSevenTVEmoteRemoved
import com.flxrs.dankchat.data.twitch.message.SystemMessageType.ChannelSevenTVEmoteRenamed
import com.flxrs.dankchat.data.twitch.message.SystemMessageType.ChannelSevenTVEmoteSetChanged
import com.flxrs.dankchat.data.twitch.message.WhisperMessage
import com.flxrs.dankchat.domain.GetChannelsUseCase
import com.flxrs.dankchat.preferences.DankChatPreferenceStore
import com.flxrs.dankchat.preferences.appearance.AppearanceSettingsDataStore
import com.flxrs.dankchat.preferences.chat.ChatSettingsDataStore
import com.flxrs.dankchat.preferences.model.ChannelWithRename
import com.flxrs.dankchat.preferences.stream.StreamsSettingsDataStore
import com.flxrs.dankchat.utils.DateTimeUtils
import com.flxrs.dankchat.utils.extensions.flatMapLatestOrDefault
import com.flxrs.dankchat.utils.extensions.moveToFront
import com.flxrs.dankchat.utils.extensions.timer
import com.flxrs.dankchat.utils.extensions.toEmoteItems
import com.flxrs.dankchat.utils.removeExifAttributes
import io.ktor.serialization.JsonConvertException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import org.koin.android.annotation.KoinViewModel
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.seconds

@KoinViewModel
class MainViewModel(
    private val chatRepository: ChatRepository,
    private val dataRepository: DataRepository,
    private val commandRepository: CommandRepository,
    private val emoteUsageRepository: EmoteUsageRepository,
    private val ignoresRepository: IgnoresRepository,
    private val channelRepository: ChannelRepository,
    private val usersRepository: UsersRepository,
    private val userStateRepository: UserStateRepository,
    private val dankChatPreferenceStore: DankChatPreferenceStore,
    private val appearanceSettingsDataStore: AppearanceSettingsDataStore,
    private val streamsSettingsDataStore: StreamsSettingsDataStore,
    private val getChannelsUseCase: GetChannelsUseCase,
    private val streamSyncRepository: StreamSyncRepository,
    private val chatRestrictionRepository: ChatRestrictionRepository,
    chatSettingsDataStore: ChatSettingsDataStore,
) : ViewModel() {

    private var fetchTimerJob: Job? = null
    private var lastDataLoadingJob: Job? = null
    private val loadedChannelData = ConcurrentHashMap.newKeySet<UserName>()
    private var lastPausedAtMillis: Long = 0L

    var started = false

    val activeChannel: StateFlow<UserName?> = chatRepository.activeChannel

    private val eventChannel = Channel<MainEvent>(Channel.CONFLATED)
    private val dataLoadingStateChannel = Channel<DataLoadingState>(Channel.CONFLATED)
    private val imageUploadStateChannel = Channel<ImageUploadState>(Channel.CONFLATED)
    private val isImageUploading = MutableStateFlow(false)
    private val isDataLoading = MutableStateFlow(false)
    private val streamData = MutableStateFlow<List<StreamData>>(emptyList())
    private val hasFetchedStreams = MutableStateFlow(false)
    private val currentSuggestionChannel = MutableStateFlow<UserName?>(null)
    private val inputSheetState = MutableStateFlow<InputSheetState>(InputSheetState.Closed)
    private val fullScreenSheetState = MutableStateFlow<FullScreenSheetState>(FullScreenSheetState.Closed)
    private val _currentStreamedChannel = MutableStateFlow<UserName?>(null)
    private val _isFullscreen = MutableStateFlow(false)
    private val _isLandscape = MutableStateFlow(false)
    private val isInputFocused = MutableStateFlow(false)
    private val isScrolling = MutableStateFlow(false)
    private val chipsExpanded = MutableStateFlow(false)
    private val repeatedSend = MutableStateFlow(RepeatedSendData(enabled = false, message = ""))
    private val _isSyncLocked = MutableStateFlow(false)
    val isSyncLocked: StateFlow<Boolean> = _isSyncLocked.asStateFlow()
    private val viewedChannelHistory = ArrayDeque<UserName>()
    private val _canGoBack = MutableStateFlow(false)
    val canGoBack: StateFlow<Boolean> = _canGoBack.asStateFlow()
    private val forwardChannelHistory = ArrayDeque<UserName>()
    private val _canGoForward = MutableStateFlow(false)
    val canGoForward: StateFlow<Boolean> = _canGoForward.asStateFlow()

    val activeChannelTitle: StateFlow<String> = combine(
        activeChannel,
        dankChatPreferenceStore.everOpenedChannelNamesFlow,
    ) { channel, _ ->
        channel?.let { dankChatPreferenceStore.getFormattedChannelName(it) }.orEmpty()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, activeChannel.value?.let { dankChatPreferenceStore.getFormattedChannelName(it) }.orEmpty())

    val onlyLiveChannels: StateFlow<Boolean> = streamsSettingsDataStore.onlyLiveChannels
        .stateIn(viewModelScope, SharingStarted.Eagerly, streamsSettingsDataStore.current().onlyLiveChannels)

    val configuredChannels: StateFlow<List<UserName>> = dankChatPreferenceStore.getChannelsWithRenamesFlow()
        .map { it.map(ChannelWithRename::channel) }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, dankChatPreferenceStore.channels)

    val visibleChannelsWithRenames: StateFlow<List<ChannelWithRename>> =
        dankChatPreferenceStore.getChannelsWithRenamesFlow()
            .map { allChannels -> allChannels.takeLast(1) }
            .distinctUntilChanged()
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.Eagerly,
                initialValue = dankChatPreferenceStore.getChannelsWithRenames().takeLast(1)
            )

    private val emotes = currentSuggestionChannel
        .flatMapLatestOrDefault(Emotes()) { dataRepository.getEmotes(it) }

    private val recentEmotes = emoteUsageRepository.getRecentUsages().distinctUntilChanged { old, new ->
        new.all { newEmote -> old.any { it.emoteId == newEmote.emoteId } }
    }

    private val roomStateText = combine(
        appearanceSettingsDataStore.showBottomInfo,
        chatSettingsDataStore.showChatModes,
        currentSuggestionChannel
    ) { showBottomInfo, roomStateEnabled, channel -> (showBottomInfo && roomStateEnabled) to channel }
        .flatMapLatest { (enabled, channel) ->
            when {
                enabled && channel != null -> channelRepository.getRoomStateFlow(channel)
                else                       -> flowOf(null)
            }
        }
        .map { it?.toDisplayText()?.ifBlank { null } }

    private val users = currentSuggestionChannel.flatMapLatestOrDefault(emptySet()) { usersRepository.getUsersFlow(it) }
    private val supibotCommands = currentSuggestionChannel.flatMapLatestOrDefault(emptyList()) { commandRepository.getSupibotCommands(it) }
    private val currentStreamInformation = combine(
        appearanceSettingsDataStore.showBottomInfo,
        streamsSettingsDataStore.showStreamsInfo,
        activeChannel,
        streamData
    ) { showBottomInfo, streamInfoEnabled, activeChannel, streamData ->
        streamData.find { it.channel == activeChannel }?.formattedData?.takeIf { showBottomInfo && streamInfoEnabled }
    }

    private val emoteSuggestions = emotes.mapLatest { emotes ->
        emotes.suggestions.map { Suggestion.EmoteSuggestion(it) }
    }

    private val userSuggestions = users.mapLatest { users ->
        users.map { Suggestion.UserSuggestion(it) }
    }

    private val supibotCommandSuggestions = supibotCommands.mapLatest { commands ->
        commands.map { Suggestion.CommandSuggestion(it) }
    }

    private val commandSuggestions = currentSuggestionChannel.flatMapLatestOrDefault(emptyList()) {
        commandRepository.getCommandTriggers(it)
    }.map { triggers -> triggers.map { Suggestion.CommandSuggestion(it) } }

    private val currentBottomText: Flow<String> =
        combine(roomStateText, currentStreamInformation, fullScreenSheetState) { roomState, streamInfo, chatSheetState ->
            listOfNotNull(roomState, streamInfo)
                .takeUnless { chatSheetState.isOpen }
                ?.joinToString(separator = " - ")
                .orEmpty()
        }

    private val shouldShowBottomText: Flow<Boolean> =
        combine(
            appearanceSettingsDataStore.showBottomInfo,
            chatSettingsDataStore.showChatModes,
            streamsSettingsDataStore.showStreamsInfo,
            fullScreenSheetState,
            currentBottomText
        ) { showBottomInfo, roomStateEnabled, streamInfoEnabled, chatSheetState, bottomText ->
            showBottomInfo && (roomStateEnabled || streamInfoEnabled) && !chatSheetState.isOpen && bottomText.isNotBlank()
        }

    private val loadingFailures = combine(dataRepository.dataLoadingFailures, chatRepository.chatLoadingFailures) { data, chat ->
        data to chat
    }.stateIn(viewModelScope, SharingStarted.Eagerly, Pair(emptySet(), emptySet()))

    private val connectionState = activeChannel
        .flatMapLatestOrDefault(ConnectionState.DISCONNECTED) { chatRepository.getConnectionState(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(stopTimeout = 5.seconds), ConnectionState.DISCONNECTED)

    val channels: StateFlow<List<UserName>?> = chatRepository.channels
        .onEach { channels ->
            if (channels != null && _currentStreamedChannel.value !in channels) {
                _currentStreamedChannel.value = null
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(stopTimeout = 5.seconds), null)

    init {
        viewModelScope.launch {
            repeatedSend.collectLatest {
                if (it.enabled && it.message.isNotBlank()) {
                    while (isActive) {
                        val activeChannel = activeChannel.value ?: break
                        val delay = userStateRepository.getSendDelay(activeChannel)
                        trySendMessageOrCommand(it.message, skipSuspendingCommands = true)
                        delay(delay)
                    }
                }
            }
        }

        viewModelScope.launch {
            dataRepository.dataUpdateEvents.collect { updateEvent ->
                when (updateEvent) {
                    is DataUpdateEventMessage.ActiveEmoteSetChanged -> chatRepository.makeAndPostSystemMessage(
                        type = ChannelSevenTVEmoteSetChanged(updateEvent.actorName, updateEvent.emoteSetName),
                        channel = updateEvent.channel
                    )

                    is DataUpdateEventMessage.EmoteSetUpdated       -> {
                        val (channel, event) = updateEvent
                        event.added.forEach { chatRepository.makeAndPostSystemMessage(ChannelSevenTVEmoteAdded(event.actorName, it.name), channel) }
                        event.updated.forEach { chatRepository.makeAndPostSystemMessage(ChannelSevenTVEmoteRenamed(event.actorName, it.oldName, it.name), channel) }
                        event.removed.forEach { chatRepository.makeAndPostSystemMessage(ChannelSevenTVEmoteRemoved(event.actorName, it.name), channel) }
                    }
                }
            }
        }

        viewModelScope.launch {
            combine(
                visibleChannelsWithRenames,
                chatRepository.channels.map { it != null }.distinctUntilChanged(),
            ) { visible, isInitialized ->
                visible to isInitialized
            }.collect { (visible, isInitialized) ->
                if (!isInitialized) return@collect
                val targetChannels = visible.map(ChannelWithRename::channel)
                if (targetChannels.isEmpty()) {
                    setActiveChannel(null)
                }
                val currentChannels = chatRepository.channels.value ?: return@collect
                if (currentChannels != targetChannels) {
                    val addedChannels = targetChannels - currentChannels.toSet()
                    addedChannels.forEach { channel ->
                        chatRepository.joinChannel(channel)
                    }

                    val removedChannels = chatRepository.updateChannels(targetChannels)
                    if (removedChannels.isNotEmpty()) {
                        loadedChannelData.removeAll(removedChannels.toSet())
                        dataRepository.removeChannels(removedChannels)
                    }
                }

                val unloadedChannels = targetChannels.filter { it !in loadedChannelData }
                if (unloadedChannels.isNotEmpty() && dankChatPreferenceStore.hasMessageHistoryAcknowledged) {
                    loadData(unloadedChannels)
                }
            }
        }

        viewModelScope.launch {
            streamSyncRepository.syncedChannel.collect { syncedChannel ->
                if (!_isSyncLocked.value) {
                    switchToSingleChannel(syncedChannel, recordPrevious = true)
                }
            }
        }
    }

    fun toggleSyncLock() {
        _isSyncLocked.update { !it }
    }

    fun navigateToPreviousChannel(): UserName? {
        while (viewedChannelHistory.isNotEmpty()) {
            val previous = viewedChannelHistory.removeLast()
            _canGoBack.value = viewedChannelHistory.isNotEmpty()
            val current = activeChannel.value ?: dankChatPreferenceStore.channels.lastOrNull()
            if (previous != current) {
                if (current != null) {
                    forwardChannelHistory.remove(current)
                    forwardChannelHistory.addLast(current)
                    _canGoForward.value = forwardChannelHistory.isNotEmpty()
                }
                switchToSingleChannel(previous, recordPrevious = false, clearForward = false)
                return previous
            }
        }
        _canGoBack.value = false
        return null
    }

    fun navigateToNextChannel(): UserName? {
        while (forwardChannelHistory.isNotEmpty()) {
            val next = forwardChannelHistory.removeLast()
            _canGoForward.value = forwardChannelHistory.isNotEmpty()
            val current = activeChannel.value ?: dankChatPreferenceStore.channels.lastOrNull()
            if (next != current) {
                if (current != null) {
                    viewedChannelHistory.remove(current)
                    viewedChannelHistory.addLast(current)
                    _canGoBack.value = viewedChannelHistory.isNotEmpty()
                }
                switchToSingleChannel(next, recordPrevious = false, clearForward = false)
                return next
            }
        }
        _canGoForward.value = false
        return null
    }

    fun switchToSingleChannel(channel: UserName, recordPrevious: Boolean = true, clearForward: Boolean = true) {
        val current = activeChannel.value ?: dankChatPreferenceStore.channels.lastOrNull()
        if (clearForward && current != channel) {
            forwardChannelHistory.clear()
            _canGoForward.value = false
        }
        if (recordPrevious && current != null && current != channel) {
            viewedChannelHistory.remove(current)
            viewedChannelHistory.addLast(current)
            viewedChannelHistory.remove(channel)
            _canGoBack.value = viewedChannelHistory.isNotEmpty()
        }
        dankChatPreferenceStore.recordOpenedChannel(channel)
        viewModelScope.launch {
            channelRepository.getChannel(channel)?.let { resolved ->
                dankChatPreferenceStore.recordOpenedChannel(channel, resolved.displayName.value)
            }
        }
        if (dankChatPreferenceStore.channels != listOf(channel)) {
            dankChatPreferenceStore.channels = listOf(channel)
        }
        if (activeChannel.value != channel) {
            setActiveChannel(channel)
        }
    }

    suspend fun syncLatestStream(): UserName? {
        val latest = streamSyncRepository.refreshLatestChannel(forceEmit = true, forceReconnectSocket = true)
        if (latest != null) {
            val wasAlreadyActive = activeChannel.value == latest && dankChatPreferenceStore.channels == listOf(latest)
            switchToSingleChannel(latest)
            if (wasAlreadyActive) {
                loadedChannelData.remove(latest)
                reconnect()
                loadData(listOf(latest))
            }
        } else {
            activeChannel.value?.let { current ->
                loadedChannelData.remove(current)
                reconnect()
                loadData(listOf(current))
            }
        }
        return latest ?: activeChannel.value
    }

    fun refreshActiveOrSyncedChannel() {
        viewModelScope.launch {
            if (!_isSyncLocked.value) {
                syncLatestStream()
            } else {
                val current = activeChannel.value
                reconnect()
                if (current != null) {
                    loadedChannelData.remove(current)
                    loadData(listOf(current))
                }
            }
        }
    }

    fun onAppPaused() {
        lastPausedAtMillis = System.currentTimeMillis()
        cancelStreamData()
    }

    fun onAppResumed() {
        fetchStreamData()
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            val pausedDurationMs = if (lastPausedAtMillis > 0L) now - lastPausedAtMillis else 0L
            lastPausedAtMillis = 0L

            if (!_isSyncLocked.value) {
                val forceSync = pausedDurationMs >= RESUME_FORCE_SYNC_MS || activeChannel.value == null
                val latest = streamSyncRepository.refreshLatestChannel(
                    forceEmit = forceSync,
                    forceReconnectSocket = pausedDurationMs >= RESUME_RECONNECT_SYNC_WS_MS,
                )
                if (latest != null && !_isSyncLocked.value && forceSync) {
                    switchToSingleChannel(latest)
                }
            }

            if (pausedDurationMs >= RESUME_RECONNECT_CHAT_MS) {
                chatRepository.reconnectIfNecessary()
                dataRepository.reconnectIfNecessary()
                if (dankChatPreferenceStore.isLoggedIn && userStateRepository.userState.value.globalEmoteSets.isEmpty()) {
                    activeChannel.value?.let { loadedChannelData.remove(it) }
                }
            }

            val current = activeChannel.value
            if (current != null &&
                current !in loadedChannelData &&
                dankChatPreferenceStore.hasMessageHistoryAcknowledged &&
                lastDataLoadingJob?.isActive != true
            ) {
                loadData(listOf(current))
            }
        }
    }

    val events = eventChannel.receiveAsFlow()

    val channelMentionCount: SharedFlow<Map<UserName, Int>> = chatRepository.channelMentionCount
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(stopTimeout = 5.seconds), replay = 1)
    val unreadMessagesMap: SharedFlow<Map<UserName, Boolean>> = chatRepository.unreadMessagesMap
        .mapLatest { map -> map.filterValues { it } }
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(stopTimeout = 5.seconds), replay = 1)

    val imageUploadState = imageUploadStateChannel.receiveAsFlow()
    val dataLoadingState = dataLoadingStateChannel.receiveAsFlow()

    val shouldColorNotification: StateFlow<Boolean> =
        combine(chatRepository.hasMentions, chatRepository.hasWhispers) { hasMentions, hasWhispers ->
            hasMentions || hasWhispers
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(stopTimeout = 5.seconds), false)

    val shouldShowViewPager: StateFlow<Boolean> = channels.mapLatest { it?.isNotEmpty() != false }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(stopTimeout = 5.seconds), true)

    val shouldShowTabs: StateFlow<Boolean> = flowOf(false)
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val shouldShowInput: StateFlow<Boolean> = combine(
        appearanceSettingsDataStore.showInput,
        shouldShowViewPager
    ) { inputEnabled, shouldShowViewPager ->
        inputEnabled && shouldShowViewPager
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(stopTimeout = 5.seconds), true)

    val shouldShowUploadProgress = combine(isImageUploading, isDataLoading) { isUploading, isDataLoading ->
        isUploading || isDataLoading
    }.stateIn(viewModelScope, started = SharingStarted.WhileSubscribed(stopTimeout = 5.seconds), false)

    private val activeRoomState: Flow<RoomState?> = activeChannel.flatMapLatest { channel ->
        when (channel) {
            null -> flowOf(null)
            else -> channelRepository.getRoomStateFlow(channel)
                .map<RoomState, RoomState?> { it }
                .onStart { emit(channelRepository.getRoomState(channel)) }
        }
    }.distinctUntilChanged()

    private data class RestrictionInput(
        val channel: UserName?,
        val connectionState: ConnectionState,
        val roomState: RoomState?,
        val userState: UserState,
        val moderation: ModerationRestriction?,
        val followStatus: FollowStatus?,
    )

    private val restrictionInput: Flow<RestrictionInput> = combine(
        combine(activeChannel, connectionState, activeRoomState, ::Triple),
        userStateRepository.userState,
        chatRestrictionRepository.moderation,
        chatRestrictionRepository.followStatus,
    ) { (channel, connectionState, roomState), userState, moderation, followStatus ->
        RestrictionInput(
            channel = channel,
            connectionState = connectionState,
            roomState = roomState?.takeIf { channel != null && it.channel == channel },
            userState = userState,
            moderation = channel?.let { moderation[it] },
            followStatus = channel?.let { followStatus[it] },
        )
    }

    /** Restrictions for the current user in the active channel, re-evaluated every second while time based restrictions are active. */
    val chatRestrictions: StateFlow<List<ChatRestriction>> = restrictionInput
        .transformLatest { input ->
            while (true) {
                val (restrictions, isTimeDependent) = computeRestrictions(input, System.currentTimeMillis())
                emit(restrictions)
                if (!isTimeDependent) break
                delay(1.seconds)
            }
        }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(stopTimeout = 5.seconds), emptyList())

    private fun computeRestrictions(input: RestrictionInput, now: Long): Pair<List<ChatRestriction>, Boolean> {
        val channel = input.channel ?: return emptyList<ChatRestriction>() to false
        if (input.connectionState != ConnectionState.CONNECTED) return emptyList<ChatRestriction>() to false
        val self = dankChatPreferenceStore.userName
        if (self != null && channel.matches(self)) return emptyList<ChatRestriction>() to false // broadcaster can always chat

        var isTimeDependent = false
        val moderationRestriction = when (val moderation = input.moderation) {
            ModerationRestriction.Banned                    -> ChatRestriction.Banned
            ModerationRestriction.PhoneVerificationRequired -> ChatRestriction.PhoneVerificationRequired
            ModerationRestriction.EmailVerificationRequired -> ChatRestriction.EmailVerificationRequired
            ModerationRestriction.ChannelSuspended          -> ChatRestriction.ChannelSuspended
            is ModerationRestriction.TimedOut               -> when (val until = moderation.untilMillis) {
                null -> ChatRestriction.TimedOut(remainingSeconds = null)
                else -> {
                    val remainingMs = until - now
                    if (remainingMs > 0) {
                        isTimeDependent = true
                        ChatRestriction.TimedOut(remainingSeconds = (remainingMs + 999) / 1000)
                    } else null
                }
            }

            null                                            -> null
        }
        if (moderationRestriction != null) {
            return listOf(moderationRestriction) to isTimeDependent
        }

        val roomState = input.roomState ?: return emptyList<ChatRestriction>() to false
        val userState = input.userState
        val isPrivileged = channel in userState.moderationChannels || channel in userState.vipChannels
        if (isPrivileged) {
            // mods & VIPs are exempt from all room modes
            return emptyList<ChatRestriction>() to false
        }

        val restrictions = buildList {
            if (roomState.isSubscriberMode && channel !in userState.subscriberChannels) {
                add(ChatRestriction.SubscribersOnly)
            }

            val followDuration = roomState.followerModeDuration?.toLong()
            if (followDuration != null) {
                when (val status = input.followStatus) {
                    is FollowStatus.Following    -> {
                        val remainingMs = status.followedAtMillis + followDuration * MILLIS_PER_MINUTE - now
                        if (remainingMs > 0) {
                            isTimeDependent = true
                            add(
                                ChatRestriction.FollowersOnly(
                                    minutes = (remainingMs + MILLIS_PER_MINUTE - 1) / MILLIS_PER_MINUTE,
                                    isCertain = true,
                                    isFollowing = true,
                                )
                            )
                        }
                    }

                    is FollowStatus.NotFollowing -> add(ChatRestriction.FollowersOnly(minutes = followDuration, isCertain = true))
                    is FollowStatus.Unknown,
                    null                         -> Unit
                }
            }

            if (roomState.isEmoteMode) add(ChatRestriction.EmoteOnly)
            if (isEmpty()) {
                roomState.slowModeWaitTime?.let { add(ChatRestriction.SlowMode(it)) }
            }
        }

        // blocking restrictions first
        return restrictions.sortedByDescending { it.blocksSending } to isTimeDependent
    }

    val inputState: StateFlow<InputState> = combine(connectionState, fullScreenSheetState, inputSheetState, chatRestrictions) { connectionState, chatSheetState, inputSheetState, restrictions ->
        val inputIsReply = inputSheetState is InputSheetState.Replying || (inputSheetState as? InputSheetState.Emotes)?.previousReply != null
        when (connectionState) {
            ConnectionState.CONNECTED               -> when {
                restrictions.isNotEmpty()                                      -> InputState.Restricted(restrictions)
                chatSheetState is FullScreenSheetState.Replies || inputIsReply -> InputState.Replying
                else                                                           -> InputState.Default
            }

            ConnectionState.CONNECTED_NOT_LOGGED_IN -> InputState.NotLoggedIn
            ConnectionState.DISCONNECTED            -> InputState.Disconnected
        }
    }.stateIn(viewModelScope, started = SharingStarted.WhileSubscribed(stopTimeout = 5.seconds), InputState.Disconnected)

    val canType: StateFlow<Boolean> = combine(connectionState, fullScreenSheetState) { connectionState, fullScreenSheetState ->
        val canTypeInConnectionState = connectionState == ConnectionState.CONNECTED || !appearanceSettingsDataStore.settings.first().autoDisableInput
        (fullScreenSheetState != FullScreenSheetState.Mention && canTypeInConnectionState)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(stopTimeout = 5.seconds), false)

    val sendIconState: StateFlow<SendIconState> = combine(canType, inputState) { canType, inputState ->
        when {
            !canType -> SendIconState.Hidden
            else     -> when (inputState) {
                InputState.NotLoggedIn,
                InputState.Disconnected   -> SendIconState.Blocked

                is InputState.Restricted  -> when {
                    inputState.restrictions.any { it.blocksSending } -> SendIconState.Blocked
                    else                                             -> SendIconState.Send
                }

                InputState.Default,
                InputState.Replying       -> SendIconState.Send
            }
        }
    }.distinctUntilChanged().stateIn(viewModelScope, SharingStarted.WhileSubscribed(stopTimeout = 5.seconds), SendIconState.Hidden)

    private data class FollowCheckTarget(val channel: UserName, val channelId: UserId, val userId: UserId)
    private val followRefreshTrigger = MutableStateFlow(0)

    init {
        viewModelScope.launch {
            activeRoomState.collect { roomState ->
                val channel = roomState?.channel ?: return@collect
                if (dankChatPreferenceStore.hasMessageHistoryAcknowledged &&
                    channel == activeChannel.value &&
                    channel !in loadedChannelData &&
                    lastDataLoadingJob?.isActive != true
                ) {
                    loadData(listOf(channel))
                }
            }
        }

        // Keep the follow status of the active channel up to date while followers-only mode is active and it matters for us
        viewModelScope.launch {
            val targetFlow = combine(activeChannel, activeRoomState, userStateRepository.userState) { channel, roomState, userState ->
                when {
                    channel == null || roomState == null || roomState.channel != channel -> null
                    !roomState.isFollowMode                                              -> null
                    !dankChatPreferenceStore.isLoggedIn                                  -> null
                    dankChatPreferenceStore.userName?.matches(channel) == true           -> null
                    channel in userState.moderationChannels                              -> null
                    channel in userState.vipChannels                                     -> null
                    else                                                                 -> {
                        val userId = userState.userId ?: dankChatPreferenceStore.userIdString
                        userId?.let { FollowCheckTarget(channel, roomState.channelId, it) }
                    }
                }
            }.distinctUntilChanged()

            combine(targetFlow, followRefreshTrigger) { target, trigger ->
                target to trigger
            }.collectLatest { (target, trigger) ->
                target ?: return@collectLatest
                var force = trigger > 0
                while (isActive) {
                    chatRestrictionRepository.refreshFollowStatusIfNeeded(target.channel, target.channelId, target.userId, force = force)
                    force = false
                    if (chatRestrictionRepository.followStatus.value[target.channel] is FollowStatus.Following) break
                    delay(FOLLOW_STATUS_RECHECK_RATE)
                }
            }
        }
    }

    data class BottomTextState(val enabled: Boolean = true, val text: String = "")

    val bottomTextState: StateFlow<BottomTextState> = shouldShowBottomText.combine(currentBottomText) { enabled, text ->
        BottomTextState(enabled, text)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(stopTimeout = 5.seconds), BottomTextState())

    val shouldShowFullscreenHelper: StateFlow<Boolean> =
        combine(
            shouldShowInput,
            shouldShowBottomText,
            currentBottomText,
            shouldShowViewPager
        ) { shouldShowInput, shouldShowBottomText, bottomText, shouldShowViewPager ->
            !shouldShowInput && shouldShowBottomText && bottomText.isNotBlank() && shouldShowViewPager
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(stopTimeout = 5.seconds), false)

    val shouldShowEmoteMenuIcon: StateFlow<Boolean> =
        combine(canType, fullScreenSheetState) { canType, chatSheetState ->
            canType && !chatSheetState.isMentionSheet
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(stopTimeout = 5.seconds), false)

    val suggestions: StateFlow<Triple<List<Suggestion.UserSuggestion>, List<Suggestion.EmoteSuggestion>, List<Suggestion.CommandSuggestion>>> = combine(
        emoteSuggestions,
        userSuggestions,
        supibotCommandSuggestions,
        commandSuggestions,
    ) { emotes, users, supibotCommands, defaultCommands ->
        Triple(users, emotes, defaultCommands + supibotCommands)
    }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(stopTimeout = 5.seconds), Triple(emptyList(), emptyList(), emptyList()))

    val emoteTabItems: StateFlow<List<EmoteMenuTabItem>> = combine(emotes, recentEmotes) { emotes, recentEmotes ->
        withContext(Dispatchers.Default) {
            val sortedEmotes = emotes.sorted
            val availableRecents = recentEmotes.mapNotNull { usage ->
                sortedEmotes
                    .firstOrNull { it.id == usage.emoteId }
                    ?.copy(emoteType = EmoteType.RecentUsageEmote)
            }

            val groupedByType = sortedEmotes.groupBy {
                when (it.emoteType) {
                    is EmoteType.ChannelTwitchEmote,
                    is EmoteType.ChannelTwitchBitEmote,
                    is EmoteType.ChannelTwitchFollowerEmote -> EmoteMenuTab.SUBS

                    is EmoteType.ChannelFFZEmote,
                    is EmoteType.ChannelBTTVEmote,
                    is EmoteType.ChannelSevenTVEmote        -> EmoteMenuTab.CHANNEL

                    else                                    -> EmoteMenuTab.GLOBAL
                }
            }
            listOf(
                async { EmoteMenuTabItem(EmoteMenuTab.RECENT, availableRecents.toEmoteItems()) },
                async { EmoteMenuTabItem(EmoteMenuTab.SUBS, groupedByType[EmoteMenuTab.SUBS]?.moveToFront(activeChannel.value).toEmoteItems()) },
                async { EmoteMenuTabItem(EmoteMenuTab.CHANNEL, groupedByType[EmoteMenuTab.CHANNEL].toEmoteItems()) },
                async { EmoteMenuTabItem(EmoteMenuTab.GLOBAL, groupedByType[EmoteMenuTab.GLOBAL].toEmoteItems()) }
            ).awaitAll()
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(stopTimeout = 5.seconds), EmoteMenuTab.entries.map { EmoteMenuTabItem(it, emptyList()) })

    val isFullscreenFlow: StateFlow<Boolean> = _isFullscreen.asStateFlow()
    val areChipsExpanded: StateFlow<Boolean> = chipsExpanded.asStateFlow()

    val shouldShowChipToggle: StateFlow<Boolean> = flowOf(false)
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val shouldShowExpandedChips: StateFlow<Boolean> = flowOf(false)
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val shouldShowStreamToggle: StateFlow<Boolean> =
        combine(
            shouldShowExpandedChips,
            activeChannel,
            _currentStreamedChannel,
            streamData
        ) { canShowChips, activeChannel, currentStream, streamData ->
            canShowChips && activeChannel != null && (currentStream != null || streamData.find { it.channel == activeChannel } != null)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(stopTimeout = 5.seconds), false)

    val hasModInChannel: StateFlow<Boolean> =
        combine(shouldShowExpandedChips, activeChannel, userStateRepository.userState) { canShowChips, channel, userState ->
            canShowChips && channel != null && channel in userState.moderationChannels
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(stopTimeout = 5.seconds), false)

    val useCustomBackHandling: StateFlow<Boolean> = combine(isFullscreenFlow, inputSheetState, fullScreenSheetState) { isFullscreen, inputSheetState, chatSheetState ->
        isFullscreen || inputSheetState.isOpen || chatSheetState.isOpen
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(stopTimeout = 5.seconds), false)

    val currentStreamedChannel: StateFlow<UserName?> = _currentStreamedChannel.asStateFlow()

    val shouldEnablePictureInPictureAutoMode: StateFlow<Boolean> = combine(
        currentStreamedChannel,
        streamsSettingsDataStore.pipEnabled,
    ) { currentStream, pipEnabled ->
        currentStream != null && pipEnabled
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(stopTimeout = 5.seconds), false)

    val isStreamActive: Boolean
        get() = currentStreamedChannel.value != null
    val isFullscreen: Boolean
        get() = isFullscreenFlow.value
    val isEmoteSheetOpen: Boolean
        get() = inputSheetState.value is InputSheetState.Emotes
    val isReplySheetOpen: Boolean
        get() = inputSheetState.value is InputSheetState.Replying
    val currentReply: InputSheetState.Replying?
        get() = inputSheetState.value as? InputSheetState.Replying
    val isWhisperTabOpen: Boolean
        get() = fullScreenSheetState.value is FullScreenSheetState.Whisper
    val isMentionTabOpen: Boolean
        get() = fullScreenSheetState.value is FullScreenSheetState.Mention

    val isFullScreenSheetClosed: Boolean
        get() = fullScreenSheetState.value is FullScreenSheetState.Closed
    val isInputSheetClosed: Boolean
        get() = inputSheetState.value is InputSheetState.Closed

    val currentRoomState: RoomState?
        get() {
            val channel = currentSuggestionChannel.value ?: return null
            return channelRepository.getRoomState(channel)
        }

    fun toggleOnlyLiveChannels() {
        viewModelScope.launch {
            val newValue = !onlyLiveChannels.value
            streamsSettingsDataStore.update { it.copy(onlyLiveChannels = newValue) }
            if (newValue) {
                fetchStreamData()
            }
        }
    }

    fun cancelDataLoad() {
        lastDataLoadingJob?.cancel()
        viewModelScope.launch {
            clearDataLoadingStates(DataLoadingState.None)
        }
    }

    fun loadData(channelList: List<UserName> = channels.value.orEmpty(), retryAttempt: Int = 0) {
        val isLoggedIn = dankChatPreferenceStore.isLoggedIn

        lastDataLoadingJob?.cancel()
        lastDataLoadingJob = viewModelScope.launch {
            clearDataLoadingStates(DataLoadingState.Loading)

            dataRepository.createFlowsIfNecessary(channels = channelList + WhisperMessage.WHISPER_CHANNEL)
            ignoresRepository.loadUserBlocks()

            val channels = getChannelsUseCase(channelList)
            awaitAll(
                async { dataRepository.loadDankChatBadges() },
                async { dataRepository.loadGlobalBadges() },
                async { commandRepository.loadSupibotCommands() },
                async { dataRepository.loadGlobalBTTVEmotes() },
                async { dataRepository.loadGlobalFFZEmotes() },
                async { dataRepository.loadGlobalSevenTVEmotes() },
                *channels.flatMap { (channelId, channel, channelDisplayName) ->
                    dankChatPreferenceStore.recordOpenedChannel(channel, channelDisplayName.value)
                    chatRepository.createFlowsIfNecessary(channel)
                    listOf(
                        async { dataRepository.loadChannelBadges(channel, channelId) },
                        async { dataRepository.loadChannelBTTVEmotes(channel, channelDisplayName, channelId) },
                        async { dataRepository.loadChannelFFZEmotes(channel, channelId) },
                        async { dataRepository.loadChannelSevenTVEmotes(channel, channelId) },
                        async { chatRepository.loadRecentMessagesIfEnabled(channel) },
                    )
                }.toTypedArray()
            )

            val dataFailures = dataRepository.dataLoadingFailures.value
            val hasGlobalEmoteFailure = dataFailures.any {
                it.step is DataLoadingStep.GlobalSevenTVEmotes ||
                    it.step is DataLoadingStep.GlobalBTTVEmotes ||
                    it.step is DataLoadingStep.GlobalFFZEmotes
            }
            val failedEmoteChannels = dataFailures.mapNotNull {
                when (val step = it.step) {
                    is DataLoadingStep.ChannelSevenTVEmotes -> step.channel
                    is DataLoadingStep.ChannelBTTVEmotes    -> step.channel
                    is DataLoadingStep.ChannelFFZEmotes     -> step.channel
                    else                                    -> null
                }
            }.toSet()
            channels.forEach { resolved ->
                if (!hasGlobalEmoteFailure && resolved.name !in failedEmoteChannels) {
                    loadedChannelData += resolved.name
                }
            }

            chatRepository.reparseAllEmotesAndBadges()

            val shouldAutoRetry = retryAttempt < MAX_DATA_LOAD_AUTO_RETRIES &&
                channelList.isNotEmpty() &&
                (channels.size < channelList.size || hasGlobalEmoteFailure || failedEmoteChannels.isNotEmpty())

            if (isLoggedIn) {
                val userState = userStateRepository.tryGetUserStateOrFallback(minChannelsSize = channelList.size)
                userState?.let {
                    dataRepository.loadUserStateEmotes(userState.globalEmoteSets, userState.followerEmoteSets)
                }
            }

            if (shouldAutoRetry) {
                delay(DATA_LOAD_AUTO_RETRY_DELAY)
                val active = activeChannel.value
                val targetToRetry = when {
                    active != null && active in channelList -> listOf(active)
                    else                                    -> channelList
                }
                if (targetToRetry.any { it !in loadedChannelData }) {
                    loadData(targetToRetry, retryAttempt = retryAttempt + 1)
                    return@launch
                }
            }

            checkFailuresAndEmitState()
        }
    }

    fun retryDataLoading(dataLoadingFailures: Set<DataLoadingFailure>, chatLoadingFailures: Set<ChatLoadingFailure>) {
        lastDataLoadingJob?.cancel()
        lastDataLoadingJob = viewModelScope.launch {
            clearDataLoadingStates(DataLoadingState.Loading)
            (dataLoadingFailures.map {
                async {
                    Log.d(TAG, "Retrying data loading step: $it")
                    when (it.step) {
                        is DataLoadingStep.GlobalSevenTVEmotes  -> dataRepository.loadGlobalSevenTVEmotes()
                        is DataLoadingStep.GlobalBTTVEmotes     -> dataRepository.loadGlobalBTTVEmotes()
                        is DataLoadingStep.GlobalFFZEmotes      -> dataRepository.loadGlobalFFZEmotes()
                        is DataLoadingStep.GlobalBadges         -> dataRepository.loadGlobalBadges()
                        is DataLoadingStep.DankChatBadges       -> dataRepository.loadDankChatBadges()
                        is DataLoadingStep.ChannelBadges        -> dataRepository.loadChannelBadges(it.step.channel, it.step.channelId)
                        is DataLoadingStep.ChannelSevenTVEmotes -> dataRepository.loadChannelSevenTVEmotes(it.step.channel, it.step.channelId)
                        is DataLoadingStep.ChannelFFZEmotes     -> dataRepository.loadChannelFFZEmotes(it.step.channel, it.step.channelId)
                        is DataLoadingStep.ChannelBTTVEmotes    -> dataRepository.loadChannelBTTVEmotes(it.step.channel, it.step.channelDisplayName, it.step.channelId)
                    }
                }
            } + chatLoadingFailures.map {
                async {
                    Log.d(TAG, "Retrying chat loading step: $it")
                    when (it.step) {
                        is ChatLoadingStep.RecentMessages -> chatRepository.loadRecentMessagesIfEnabled(it.step.channel)
                    }
                }
            }).awaitAll()

            val retriedSevenTvChannels = dataLoadingFailures
                .mapNotNull { (it.step as? DataLoadingStep.ChannelSevenTVEmotes)?.channel }
                .toSet()
            val failedSevenTvChannels = dataRepository.dataLoadingFailures.value
                .mapNotNull { (it.step as? DataLoadingStep.ChannelSevenTVEmotes)?.channel }
                .toSet()
            retriedSevenTvChannels.forEach { retried ->
                if (retried !in failedSevenTvChannels) {
                    loadedChannelData += retried
                }
            }

            chatRepository.reparseAllEmotesAndBadges()

            checkFailuresAndEmitState()
        }
    }

    fun getLastMessage() = chatRepository.getLastMessage()

    fun getChannels(): List<UserName> = channels.value.orEmpty()

    fun getActiveChannel(): UserName? = activeChannel.value

    fun blockUser() = viewModelScope.launch {
        runCatching {
            if (!dankChatPreferenceStore.isLoggedIn) {
                return@launch
            }

            val activeChannel = getActiveChannel() ?: return@launch
            val channelId = channelRepository.getChannel(activeChannel)?.id ?: return@launch
            ignoresRepository.addUserBlock(channelId, activeChannel)
        }
    }

    fun setActiveChannel(channel: UserName?) {
        repeatedSend.update { it.copy(enabled = false) }
        chatRepository.setActiveChannel(channel)
        currentSuggestionChannel.value = channel
    }

    fun setSuggestionChannel(channel: UserName) {
        currentSuggestionChannel.value = channel
    }

    fun setFullScreenSheetState(state: FullScreenSheetState) {
        repeatedSend.update { it.copy(enabled = false) }
        fullScreenSheetState.update { state }
        when (state) {
            FullScreenSheetState.Whisper -> chatRepository.clearMentionCount(WhisperMessage.WHISPER_CHANNEL) // TODO check clearing when already in whisper tab
            FullScreenSheetState.Mention -> chatRepository.clearMentionCounts()
            else                         -> Unit
        }
    }

    fun setEmoteInputSheetState() {
        inputSheetState.update {
            when (it) {
                is InputSheetState.Emotes -> it
                else                      -> InputSheetState.Emotes(previousReply = it as? InputSheetState.Replying)
            }
        }
    }

    fun setReplyingInputSheetState(replyMessageId: String, replyName: UserName) {
        inputSheetState.update {
            InputSheetState.Replying(replyMessageId, replyName)
        }
    }

    fun closeInputSheet(keepPreviousReply: Boolean = true): InputSheetState {
        inputSheetState.update {
            (it as? InputSheetState.Emotes)?.previousReply?.takeIf { keepPreviousReply } ?: InputSheetState.Closed
        }
        return inputSheetState.value
    }

    fun clear(channel: UserName) = chatRepository.clear(channel)
    fun clearMentionCount(channel: UserName) = chatRepository.clearMentionCount(channel)
    fun clearUnreadMessage(channel: UserName) = chatRepository.clearUnreadMessage(channel)
    fun reconnect() = viewModelScope.launch {
        chatRepository.closeAndReconnect()
        dataRepository.reconnect()
        followRefreshTrigger.update { it + 1 }
    }

    fun joinChannel(channel: UserName): List<UserName> = chatRepository.joinChannel(channel)
    fun trySendMessageOrCommand(message: String, skipSuspendingCommands: Boolean = false) = viewModelScope.launch {
        val channel = currentSuggestionChannel.value ?: return@launch
        val chatState = fullScreenSheetState.value
        val inputSheetState = inputSheetState.value
        val replyIdOrNull = chatState.replyIdOrNull ?: inputSheetState.replyIdOrNull
        val commandResult = runCatching {
            when (chatState) {
                FullScreenSheetState.Whisper -> commandRepository.checkForWhisperCommand(message, skipSuspendingCommands)
                else                         -> {
                    val roomState = currentRoomState ?: return@launch
                    val userState = userStateRepository.userState.value
                    val shouldSkip = skipSuspendingCommands || chatState is FullScreenSheetState.Replies
                    commandRepository.checkForCommands(message, channel, roomState, userState, shouldSkip)
                }
            }
        }.getOrElse {
            eventChannel.send(MainEvent.Error(it))
            return@launch
        }

        when (commandResult) {
            is CommandResult.Accepted,
            is CommandResult.Blocked               -> Unit

            is CommandResult.IrcCommand,
            is CommandResult.NotFound              -> chatRepository.sendMessage(message, replyIdOrNull)

            is CommandResult.AcceptedTwitchCommand -> {
                if (commandResult.command == TwitchCommand.Whisper) {
                    chatRepository.fakeWhisperIfNecessary(message)
                }
                if (commandResult.response != null) {
                    chatRepository.makeAndPostCustomSystemMessage(commandResult.response, channel)
                }
            }

            is CommandResult.AcceptedWithResponse  -> chatRepository.makeAndPostCustomSystemMessage(commandResult.response, channel)
            is CommandResult.Message               -> chatRepository.sendMessage(commandResult.message, replyIdOrNull)
        }

        if (commandResult != CommandResult.NotFound && commandResult != CommandResult.IrcCommand) {
            chatRepository.appendLastMessage(channel, message)
        }
    }

    fun setRepeatedSend(enabled: Boolean, message: String) = repeatedSend.update {
        RepeatedSendData(enabled, message)
    }

    fun updateChannels(channels: List<UserName>) = viewModelScope.launch {
        val removed = chatRepository.updateChannels(channels)
        loadedChannelData.removeAll(removed.toSet())
        dataRepository.removeChannels(removed)
    }

    fun closeAndReconnect() {
        loadedChannelData.clear()
        chatRepository.closeAndReconnect()
        if (dankChatPreferenceStore.isLoggedIn) {
            fetchStreamData()
        }
        loadData()
    }

    @SuppressLint("BuildListAdds")
    fun reloadEmotes(channelName: UserName) = viewModelScope.launch {
        loadedChannelData.remove(channelName)
        val isLoggedIn = dankChatPreferenceStore.isLoggedIn
        dataLoadingStateChannel.send(DataLoadingState.Loading)
        isDataLoading.update { true }

        if (isLoggedIn) {
            // reconnect to retrieve an an up-to-date GLOBALUSERSTATE
            userStateRepository.clearUserStateEmotes()
            chatRepository.reconnect(reconnectPubsub = false)
        }

        val channel = channelRepository.getChannel(channelName)

        buildList {
            this += launch { dataRepository.loadDankChatBadges() }
            this += launch { dataRepository.loadGlobalBTTVEmotes() }
            this += launch { dataRepository.loadGlobalFFZEmotes() }
            this += launch { dataRepository.loadGlobalSevenTVEmotes() }
            if (channel != null) {
                this += launch { dataRepository.loadChannelBadges(channelName, channel.id) }
                this += launch { dataRepository.loadChannelBTTVEmotes(channelName, channel.displayName, channel.id) }
                this += launch { dataRepository.loadChannelFFZEmotes(channelName, channel.id) }
                this += launch { dataRepository.loadChannelSevenTVEmotes(channelName, channel.id) }
            }
        }.joinAll()

        if (channel != null) {
            val failedSevenTvChannels = dataRepository.dataLoadingFailures.value
                .mapNotNull { (it.step as? DataLoadingStep.ChannelSevenTVEmotes)?.channel }
                .toSet()
            if (channelName !in failedSevenTvChannels) {
                loadedChannelData += channelName
            }
        }

        chatRepository.reparseAllEmotesAndBadges()

        if (!isLoggedIn) {
            checkFailuresAndEmitState()
            return@launch
        }

        val channels = channels.value ?: listOfNotNull(channel?.name)
        val userState = userStateRepository.tryGetUserStateOrFallback(minChannelsSize = channels.size)
        userState?.let {
            dataRepository.loadUserStateEmotes(userState.globalEmoteSets, userState.followerEmoteSets)
        }

        checkFailuresAndEmitState()
    }

    fun uploadMedia(file: File, imageCapture: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            // only remove exif data if an image was selected
            if (imageCapture) {
                runCatching { file.removeExifAttributes() }
            }

            imageUploadStateChannel.send(ImageUploadState.Loading)
            isImageUploading.update { true }
            val result = dataRepository.uploadMedia(file)
            val state = result.fold(
                onSuccess = {
                    file.delete()
                    ImageUploadState.Finished(it)
                },
                onFailure = {
                    val message = when (it) {
                        is ApiException -> "${it.status} ${it.message}"
                        else            -> it.stackTraceToString()
                    }
                    ImageUploadState.Failed(message, file, imageCapture)
                }
            )
            imageUploadStateChannel.send(state)
            isImageUploading.update { false }
        }
    }

    fun fetchStreamData(channels: List<UserName>? = dankChatPreferenceStore.channels) {
        cancelStreamData()
        val initialChannels = channels ?: dankChatPreferenceStore.channels
        if (initialChannels.isEmpty()) {
            streamData.value = emptyList()
            hasFetchedStreams.value = true
            return
        }

        viewModelScope.launch {
            val settings = streamsSettingsDataStore.settings.first()
            if (!dankChatPreferenceStore.isLoggedIn || (!settings.fetchStreams && !settings.onlyLiveChannels)) {
                return@launch
            }

            fetchTimerJob = timer(STREAM_REFRESH_RATE) {
                val currentChannels = dankChatPreferenceStore.channels
                if (currentChannels.isEmpty()) {
                    streamData.value = emptyList()
                    hasFetchedStreams.value = true
                    return@timer
                }

                val rawStreams = dataRepository.getStreams(currentChannels)
                if (rawStreams != null) {
                    val data = rawStreams.map {
                        val uptime = DateTimeUtils.calculateUptime(it.startedAt)
                        val category = it.category
                            ?.takeIf { settings.showStreamCategory }
                            ?.ifBlank { null }
                        val formatted = dankChatPreferenceStore.formatViewersString(it.viewerCount, uptime, category)

                        StreamData(channel = it.userLogin, formattedData = formatted)
                    }

                    streamData.value = data
                    hasFetchedStreams.value = true
                } else if (!hasFetchedStreams.value) {
                    hasFetchedStreams.value = true
                }
            }
        }
    }

    fun cancelStreamData() {
        fetchTimerJob?.cancel()
        fetchTimerJob = null
    }

    fun setCurrentStream(value: UserName?) {
        _currentStreamedChannel.update { value }
    }

    fun toggleStream() {
        chipsExpanded.update { false }
        _currentStreamedChannel.update {
            when (it) {
                null -> activeChannel.value
                else -> null
            }
        }
    }

    fun setInputFocus(value: Boolean) {
        isInputFocused.value = value
    }

    fun toggleFullscreen() {
        chipsExpanded.update { false }
        _isFullscreen.update { !it }
    }

    fun toggleInput() {
        viewModelScope.launch {
            appearanceSettingsDataStore.update { it.copy(showInput = !it.showInput) }
        }
    }

    fun setIsLandscape(value: Boolean) {
        _isLandscape.update { value }
    }

    fun isScrolling(value: Boolean) {
        isScrolling.value = value
    }

    fun toggleChipsExpanded() {
        chipsExpanded.update { !it }
    }

    fun changeRoomState(index: Int, enabled: Boolean, time: String = "") {
        val base = when (index) {
            0    -> "/emoteonly"
            1    -> "/subscribers"
            2    -> "/slow"
            3    -> "/uniquechat"
            else -> "/followers"
        }

        val command = buildString {
            append(base)

            if (!enabled) {
                append("off")
            }

            if (time.isNotBlank()) {
                append(" $time")
            }
        }

        trySendMessageOrCommand(command)
    }

    fun addEmoteUsage(id: String) = viewModelScope.launch {
        emoteUsageRepository.addEmoteUsage(id)
    }

    private suspend fun checkFailuresAndEmitState() {
        val (dataFailures, chatFailures) = loadingFailures.value
        dataFailures.forEach {
            val status = (it.failure as? ApiException)?.status?.value?.toString() ?: "0"
            when (it.step) {
                is DataLoadingStep.ChannelSevenTVEmotes -> chatRepository.makeAndPostSystemMessage(SystemMessageType.ChannelSevenTVEmotesFailed(status), it.step.channel)
                is DataLoadingStep.ChannelBTTVEmotes    -> chatRepository.makeAndPostSystemMessage(ChannelBTTVEmotesFailed(status), it.step.channel)
                is DataLoadingStep.ChannelFFZEmotes     -> chatRepository.makeAndPostSystemMessage(ChannelFFZEmotesFailed(status), it.step.channel)
                else                                    -> Unit
            }
        }

        val steps = dataFailures.map(DataLoadingFailure::step).toMergedStrings() + chatFailures.map(ChatLoadingFailure::step).toMergedStrings()
        val failures = dataFailures.map(DataLoadingFailure::failure) + chatFailures.map(ChatLoadingFailure::failure)
        val state = when (val errorCount = dataFailures.size + chatFailures.size) {
            0    -> DataLoadingState.Finished
            1    -> {
                val step = steps.firstOrNull()
                val failure = failures.firstOrNull()
                val message = buildString {
                    if (step != null) {
                        append(step)
                        append(": ")
                    }
                    append(failure?.toErrorMessage().orEmpty())
                }

                DataLoadingState.Failed(message, errorCount, dataFailures, chatFailures)
            }

            else -> {
                val message = failures
                    .groupBy { it.message }.values
                    .maxBy { it.size }
                    .let {
                        buildString {
                            append(steps.joinToString())

                            val error = it.firstOrNull()?.toErrorMessage()
                            if (error != null) {
                                append("\n")
                                append(error)
                            }
                        }
                    }

                DataLoadingState.Failed(message, errorCount, dataFailures, chatFailures)
            }
        }

        clearDataLoadingStates(state)
    }

    private suspend fun clearDataLoadingStates(state: DataLoadingState) {
        chatRepository.clearChatLoadingFailures()
        dataRepository.clearDataLoadingFailures()
        dataLoadingStateChannel.send(state)
        isDataLoading.update { state is DataLoadingState.Loading }
    }

    private fun Throwable.toErrorMessage(): String {
        return when (this) {
            is JsonConvertException -> (cause as? SerializationException ?: this).toString()

            is ApiException         -> buildString {
                append("${url}(${status.value})")
                if (message != null) {
                    append(": $message")
                }
            }

            else                    -> toString()
        }
    }

    private fun clearEmoteUsages() = viewModelScope.launch {
        emoteUsageRepository.clearUsages()
    }

    private fun clearIgnores() = ignoresRepository.clearIgnores()

    fun clearDataForLogout() {
        CookieManager.getInstance().removeAllCookies(null)
        WebStorage.getInstance().deleteAllData()

        dankChatPreferenceStore.clearLogin()
        userStateRepository.clear()
        streamData.value = emptyList()
        hasFetchedStreams.value = false

        closeAndReconnect()
        clearIgnores()
        clearEmoteUsages()
    }

    companion object {
        private val TAG = MainViewModel::class.java.simpleName
        private val STREAM_REFRESH_RATE = 30.seconds
        private const val MILLIS_PER_MINUTE = 60_000L
        private val FOLLOW_STATUS_RECHECK_RATE = 30.seconds
        private const val RESUME_RECONNECT_CHAT_MS = 15_000L
        private const val RESUME_RECONNECT_SYNC_WS_MS = 30_000L
        private const val RESUME_FORCE_SYNC_MS = 60_000L
        private const val MAX_DATA_LOAD_AUTO_RETRIES = 2
        private val DATA_LOAD_AUTO_RETRY_DELAY = 2.seconds
    }
}
