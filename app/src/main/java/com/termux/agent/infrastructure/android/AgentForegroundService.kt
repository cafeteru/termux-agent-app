package com.termux.agent.infrastructure.android

import com.termux.agent.domain.model.AdapterPermissionRequired
import com.termux.agent.domain.model.AdapterTurnCompleted
import com.termux.agent.infrastructure.ssh.ConnectionChecking
import com.termux.agent.infrastructure.ssh.ConnectionConnected
import com.termux.agent.infrastructure.ssh.ConnectionError
import com.termux.agent.infrastructure.ssh.ConnectionDisconnected
import com.termux.agent.R
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.termux.agent.application.config.AppConfig
import com.termux.agent.domain.model.AdapterEvent
import com.termux.agent.domain.model.AgentState
import com.termux.agent.infrastructure.ssh.ConnectionState
import com.termux.agent.infrastructure.ssh.SshConfigStore
import com.termux.agent.infrastructure.ssh.SshPtySession
import com.termux.agent.infrastructure.ssh.SshSessionManager
import com.termux.agent.infrastructure.ssh.TermuxConnectionChecker
import com.termux.agent.presentation.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * Foreground service keeping the Termux SSH PTY session alive across app backgrounding
 * and surfacing interactive notifications for agent tool permissions and turn completion.
 */
class AgentForegroundService : Service() {
    private val executor = Executors.newSingleThreadExecutor()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observerJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureNotificationChannels()
        startForegroundWithState(SshSessionManager.connectionState.value)
        startObservingSessionEvents()
        when (intent?.action) {
            ACTION_DISCONNECT -> {
                observerJob?.cancel()
                observerJob = null
                stopForeground(STOP_FOREGROUND_REMOVE)
                getSystemService(NotificationManager::class.java)?.cancelAll()
                executor.execute {
                    SshSessionManager.disconnect()
                    stopSelfResult(startId)
                }
                return START_NOT_STICKY
            }
            ACTION_RESOLVE_PERMISSION -> {
                resolvePermissionFrom(intent)
                return START_NOT_STICKY
            }
        }

        if (intent?.action == ACTION_CONNECT || intent == null) {
            executor.execute {
                val config = SshConfigStore.load(this)
                SshSessionManager.connect(
                    isTermuxInstalled = {
                        TermuxConnectionChecker.isTermuxInstalled(packageManager)
                    },
                    config = config
                )
            }
        }

        return START_NOT_STICKY
    }

    override fun onDestroy() {
        serviceScope.cancel()
        executor.shutdownNow()
        SshSessionManager.sessions.value.forEach { cancelAlertNotifications(it.id) }
        thread(start = true, isDaemon = true, name = "termux-ssh-disconnect") {
            SshSessionManager.disconnect()
        }
        super.onDestroy()
    }

    private fun resolvePermissionFrom(intent: Intent) {
        val allow = intent.getBooleanExtra(EXTRA_ALLOW, true)
        val optionIndex = if (intent.hasExtra(EXTRA_OPTION_INDEX)) {
            intent.getIntExtra(EXTRA_OPTION_INDEX, 0)
        } else null
        val sessionId = intent.getStringExtra(EXTRA_SESSION_ID)
            ?: SshSessionManager.activeSession.value.id
        val permissionId = intent.getStringExtra(EXTRA_PERMISSION_ID)
        val pending = SshSessionManager.session(sessionId)?.adapterEvent?.value as? AdapterPermissionRequired
        // A newer request owns the notification; leave it for the user to answer.
        if (permissionId != null && pending != null && pending.id != permissionId) return

        cancelPermissionNotification(sessionId)
        executor.execute {
            SshSessionManager.resolvePermission(sessionId, permissionId, allow, optionIndex)
        }
    }

    private fun startObservingSessionEvents() {
        if (observerJob?.isActive == true) return
        observerJob = serviceScope.launch {
            launch {
                SshSessionManager.connectionState.collect { state ->
                    updateNotification(state)
                    if (state !is ConnectionConnected) {
                        SshSessionManager.sessions.value.forEach { cancelPermissionNotification(it.id) }
                    }
                }
            }
            launch {
                val observed = mutableMapOf<String, Job>()
                SshSessionManager.sessions.collect { sessions ->
                    val open = sessions.map { it.id }.toSet()
                    (observed.keys - open).forEach { closedId ->
                        observed.remove(closedId)?.cancel()
                        cancelAlertNotifications(closedId)
                    }
                    sessions.filter { it.id !in observed }.forEach { session ->
                        observed[session.id] = launch { observeSession(session) }
                    }
                }
            }
        }
    }

    private suspend fun observeSession(session: SshPtySession) = coroutineScope {
        launch {
            session.adapterEvent.collect { event ->
                handleAdapterEvent(session, event)
            }
        }
        launch {
            session.agentState.collect { state ->
                if (state != AgentState.WAITING_PERMISSION) {
                    cancelPermissionNotification(session.id)
                }
            }
        }
    }

    private fun handleAdapterEvent(session: SshPtySession, event: AdapterEvent?) {
        when (event) {
            is AdapterPermissionRequired -> showPermissionNotification(session, event)
            is AdapterTurnCompleted -> {
                cancelPermissionNotification(session.id)
                showTurnCompletedNotification(session, event)
            }
            else -> Unit
        }
    }

    /** Names the agent and, when it was launched in a project, its folder. */
    private fun sessionLabel(session: SshPtySession): String {
        val folder = session.workspacePath.value.trimEnd('/').substringAfterLast('/')
        val agentName = session.activeAdapter.value.name
        return if (folder.isBlank()) agentName else "$agentName · $folder"
    }

    private fun openSessionIntent(session: SshPtySession, requestCode: Int): PendingIntent =
        PendingIntent.getActivity(
            this,
            requestCode,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_SESSION_ID, session.id)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun permissionIntent(
        session: SshPtySession,
        event: AdapterPermissionRequired,
        allow: Boolean,
        requestCode: Int
    ): PendingIntent = PendingIntent.getService(
        this,
        requestCode,
        Intent(this, AgentForegroundService::class.java).apply {
            action = ACTION_RESOLVE_PERMISSION
            putExtra(EXTRA_ALLOW, allow)
            putExtra(EXTRA_SESSION_ID, session.id)
            putExtra(EXTRA_PERMISSION_ID, event.id)
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    /** Each session needs its own request codes, or one PendingIntent would overwrite another. */
    private fun requestCode(session: SshPtySession, slot: Int): Int =
        REQUEST_CODE_BASE + session.number * REQUEST_CODES_PER_SESSION + slot

    private fun startForegroundWithState(state: ConnectionState) {
        val notification = buildNotification(state)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(state: ConnectionState) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIFICATION_ID, buildNotification(state))
    }

    private fun showPermissionNotification(session: SshPtySession, event: AdapterPermissionRequired) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val agentName = sessionLabel(session)
        val isTerminalQuestion = event.tool == AdapterPermissionRequired.TERMINAL_QUESTION_TOOL
        val title = if (isTerminalQuestion) {
            "Pregunta de la terminal ($agentName)"
        } else {
            "Permiso requerido ($agentName)"
        }
        val contentText = if (isTerminalQuestion) {
            event.command
        } else if (event.command.isNotBlank()) {
            "${event.tool}: ${event.command}"
        } else {
            "${event.tool} solicita confirmación"
        }

        val openAppIntent = openSessionIntent(session, requestCode(session, 0))
        val allowIntent = permissionIntent(session, event, true, requestCode(session, 1))
        val denyIntent = permissionIntent(session, event, false, requestCode(session, 2))

        val notification = NotificationCompat.Builder(this, CHANNEL_ALERTS_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(getColor(R.color.notification_accent))
            .setContentTitle(title)
            .setContentText(contentText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(contentText))
            .setContentIntent(openAppIntent)
            .addAction(android.R.drawable.ic_media_play, if (isTerminalQuestion) "Sí" else "Permitir", allowIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, if (isTerminalQuestion) "No" else "Denegar", denyIntent)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setOnlyAlertOnce(true)
            .setAutoCancel(false)
            .build()

        manager.notify(session.id, NOTIFICATION_ID_PERMISSION, notification)
    }

    private fun showTurnCompletedNotification(session: SshPtySession, event: AdapterTurnCompleted) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val agentName = sessionLabel(session)
        val title = "Tarea completada ($agentName)"
        val text = event.summary.ifBlank { "El agente ha completado su turno." }

        val openAppIntent = openSessionIntent(session, requestCode(session, 3))

        val notification = NotificationCompat.Builder(this, CHANNEL_ALERTS_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(getColor(R.color.notification_accent))
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openAppIntent)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setAutoCancel(true)
            .build()

        manager.notify(session.id, NOTIFICATION_ID_COMPLETED, notification)
    }

    private fun cancelPermissionNotification(sessionId: String) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.cancel(sessionId, NOTIFICATION_ID_PERMISSION)
    }

    private fun cancelAlertNotifications(sessionId: String) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.cancel(sessionId, NOTIFICATION_ID_PERMISSION)
        manager.cancel(sessionId, NOTIFICATION_ID_COMPLETED)
    }

    private fun ensureNotificationChannels() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val sessionChannel = NotificationChannel(
            CHANNEL_ID,
            CHANNEL_NAME,
            NotificationManager.IMPORTANCE_LOW
        )
        val alertsChannel = NotificationChannel(
            CHANNEL_ALERTS_ID,
            CHANNEL_ALERTS_NAME,
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Alertas interactivas de confirmación de herramientas y finalización de turnos."
        }
        manager.createNotificationChannel(sessionChannel)
        manager.createNotificationChannel(alertsChannel)
    }

    private fun buildNotification(state: ConnectionState): Notification {
        val text = when (state) {
            ConnectionChecking -> "Conectando por SSH a Termux..."
            is ConnectionConnected -> "Conectado (${state.host}:${state.port})"
            is ConnectionError -> "Error: ${state.reason}"
            ConnectionDisconnected -> "Desconectado de Termux"
        }
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val disconnectIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, AgentForegroundService::class.java).apply {
                action = ACTION_DISCONNECT
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(getColor(R.color.notification_accent))
            .setContentTitle("Termux Agent")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openAppIntent)
            .addAction(0, "Desconectar", disconnectIntent)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "termux_agent_session"
        const val CHANNEL_NAME = "Sesión SSH de Termux"
        const val CHANNEL_ALERTS_ID = "termux_agent_alerts"
        const val CHANNEL_ALERTS_NAME = "Alertas de Agente (Permisos y Finalización)"

        const val NOTIFICATION_ID = 1001
        const val NOTIFICATION_ID_PERMISSION = 2001
        const val NOTIFICATION_ID_COMPLETED = 2002

        private const val REQUEST_CODE_BASE = 100
        private const val REQUEST_CODES_PER_SESSION = 4

        const val ACTION_CONNECT = "com.termux.agent.action.CONNECT"
        const val ACTION_DISCONNECT = "com.termux.agent.action.DISCONNECT"
        const val ACTION_RESOLVE_PERMISSION = "com.termux.agent.action.RESOLVE_PERMISSION"
        const val EXTRA_ALLOW = "extra_allow"
        const val EXTRA_OPTION_INDEX = "extra_option_index"
        const val EXTRA_SESSION_ID = "extra_session_id"
        const val EXTRA_PERMISSION_ID = "extra_permission_id"

        /**
         * Starts the foreground service and initiates an SSH PTY connection using saved settings.
         */
        fun connect(context: Context) {
            val intent = Intent(context, AgentForegroundService::class.java).apply {
                action = ACTION_CONNECT
            }
            ContextCompat.startForegroundService(context, intent)
        }

        /**
         * Dispatches a permission resolution decision (allow / deny) to the agent of [sessionId].
         */
        fun resolvePermission(
            context: Context,
            allow: Boolean,
            optionIndex: Int? = null,
            sessionId: String? = null,
            permissionId: String? = null
        ) {
            val intent = Intent(context, AgentForegroundService::class.java).apply {
                action = ACTION_RESOLVE_PERMISSION
                putExtra(EXTRA_ALLOW, allow)
                optionIndex?.let { putExtra(EXTRA_OPTION_INDEX, it) }
                sessionId?.let { putExtra(EXTRA_SESSION_ID, it) }
                permissionId?.let { putExtra(EXTRA_PERMISSION_ID, it) }
            }
            context.startService(intent)
        }

        /**
         * Requests disconnecting the active PTY session and stopping the foreground service.
         */
        fun disconnect(context: Context) {
            val intent = Intent(context, AgentForegroundService::class.java).apply {
                action = ACTION_DISCONNECT
            }
            context.startService(intent)
        }
    }
}
