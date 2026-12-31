package com.charli.auraxrlauncher.immersive.spatial

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleCoroutineScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.xr.arcore.Hand
import androidx.xr.arcore.HandJointType
import androidx.xr.arcore.TrackingState
import androidx.xr.runtime.HandTrackingMode
import androidx.xr.runtime.Session
import androidx.xr.runtime.SessionConfigureSuccess
import androidx.xr.runtime.math.FloatSize2d
import androidx.xr.runtime.math.IntSize2d
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Ray
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.EntityMoveListener
import androidx.xr.scenecore.GltfModel
import androidx.xr.scenecore.GltfModelEntity
import androidx.xr.scenecore.InputEvent
import androidx.xr.scenecore.InteractableComponent
import androidx.xr.scenecore.MovableComponent
import androidx.xr.scenecore.PanelEntity
import androidx.xr.scenecore.Space
import androidx.xr.scenecore.SpatialCapability
import androidx.xr.scenecore.scene
import com.charli.auraxrlauncher.immersive.MainActivity
import com.charli.auraxrlauncher.immersive.data.AppStateRepository
import com.charli.auraxrlauncher.immersive.model.InstalledApp
import com.charli.auraxrlauncher.immersive.model.SortOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Renders the enhanced app launcher as real-space 3D holographic orbs using
 * Jetpack XR SceneCore (`GltfModelEntity` + lightweight native-View circular
 * `PanelEntity`), `InteractableComponent`, `MovableComponent.createCustomMovable`,
 * and lifecycle-scoped ARCore bare-hand proximity tracking.
 *
 * Avoids `ComposeView` inside SceneCore `PanelEntity`s to prevent 19 simultaneous
 * `WindowRecomposer` / `SurfaceControlViewHost` trees, main-thread ANRs, and
 * heavy JNI local-reference churn.
 */
class HolographicLauncherScene(
    private val activity: ComponentActivity,
    private val scope: LifecycleCoroutineScope,
    private val session: Session,
    private val onLaunchApp: (String) -> Unit,
    private val onRefreshApps: () -> Unit,
    private val onOpenAccessibilitySettings: () -> Unit,
    private val onOpenUsageSettings: () -> Unit,
) {
    companion object {
        private const val TAG = "AuraXRLauncherHolo"
        private const val ORB_ASSET_IDLE = "models/app_bubble_orb.glb"
        private const val ORB_ASSET_ACTIVE = "models/app_bubble_orb_active.glb"
        private const val BUBBLE_FACE_SIZE_M = 0.145f
        private const val BUBBLE_FACE_Z_OFFSET_M = 0.072f
        private const val HAND_PROXIMITY_M = 0.12f
        private const val PINCH_CLOSE_M = 0.032f
        private const val PINCH_OPEN_M = 0.048f

        private val iconCache = ConcurrentHashMap<String, Drawable>()
    }

    private class BubbleNode(
        val packageName: String,
        val homePose: Pose,
        val anchor: Entity,
        val orbEntity: GltfModelEntity,
        val facePanel: PanelEntity,
        val faceView: BubbleFaceView,
        val detector: GrabLaunchDetector,
        var lastState: BubbleGrabState = BubbleGrabState.IDLE,
    )

    private val mainExecutor = activity.mainExecutor
    private var rootEntity: Entity? = null
    private var controlPillEntity: PanelEntity? = null
    private var controlPillView: ControlPillView? = null
    private var idleOrbModel: GltfModel? = null
    private var activeOrbModel: GltfModel? = null
    private val activeNodes = mutableListOf<BubbleNode>()

    private var currentPage = 0
    private var pageCount = 1
    private var sortOrder = SortOrder.ALPHABETICAL
    private var statusMessage = "Reach out & grab an orb to launch"
    private var handTrackingActive = false

    private var latestApps: List<InstalledApp> = emptyList()
    private var latestOpenPackages: Set<String> = emptySet()
    private var lastRenderedSignature: String? = null

    private var observeJob: Job? = null
    private val handJobs = mutableListOf<Job>()
    private var initialized = false
    private var disposed = false

    fun start() {
        if (initialized || disposed) return
        initialized = true
        scope.launch {
            try {
                session.scene.requestFullSpaceMode()
                Log.i(TAG, "Requested Full Space mode for holographic launcher")

                runCatching {
                    session.scene.spatialEnvironment.preferredPassthroughOpacity = 1.0f
                }.onFailure {
                    Log.w(TAG, "Passthrough opacity adjustment unavailable", it)
                }

                val caps = session.scene.spatialCapabilities
                Log.i(TAG, "Initial spatialCapabilities=$caps")
                if (caps.contains(SpatialCapability.SPATIAL_3D_CONTENT)) {
                    setupSpatialScene()
                }
                session.scene.addSpatialCapabilitiesChangedListener(mainExecutor) { newCaps ->
                    Log.i(TAG, "SpatialCapabilities changed=$newCaps")
                    if (!disposed && newCaps.contains(SpatialCapability.SPATIAL_3D_CONTENT) && rootEntity == null) {
                        scope.launch { setupSpatialScene() }
                    }
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to start HolographicLauncherScene", t)
            }
        }
    }

    private suspend fun setupSpatialScene() {
        if (disposed || rootEntity != null) return
        try {
            val idleBytes = withContext(Dispatchers.IO) {
                activity.assets.open(ORB_ASSET_IDLE).use { it.readBytes() }
            }
            val activeBytes = withContext(Dispatchers.IO) {
                activity.assets.open(ORB_ASSET_ACTIVE).use { it.readBytes() }
            }
            idleOrbModel = GltfModel.create(session, idleBytes, ORB_ASSET_IDLE)
            activeOrbModel = GltfModel.create(session, activeBytes, ORB_ASSET_ACTIVE)
            Log.i(TAG, "Loaded holographic orb GLB models (${idleBytes.size}B / ${activeBytes.size}B)")

            val root = Entity.create(
                session = session,
                name = "AuraHoloConstellationRoot",
                pose = Pose.Identity,
                parent = session.scene.activitySpace,
            )
            rootEntity = root

            // Hide the flat main panel window so everything lives as real-space 3D holographic items.
            runCatching {
                session.scene.mainPanelEntity.setEnabled(false)
            }.onFailure {
                Log.w(TAG, "Could not hide mainPanelEntity", it)
            }

            spawnControlPill(root)
            tryEnableHandTracking()
            startObservingApps()
        } catch (t: Throwable) {
            Log.e(TAG, "setupSpatialScene failed", t)
            setStatus("XR scene init error: ${t.message}")
        }
    }

    private fun startObservingApps() {
        observeJob?.cancel()
        observeJob = scope.launch {
            combine(
                AppStateRepository.installedApps,
                AppStateRepository.openPackages,
                AppStateRepository.sessionRecentMs,
                AppStateRepository.usageRecentMs,
            ) { apps, openPkgs, _, _ ->
                Pair(apps, openPkgs)
            }.collect { (apps, openPkgs) ->
                if (disposed) return@collect
                latestApps = apps
                latestOpenPackages = openPkgs
                rebuildBubbles()
            }
        }
    }

    private fun rebuildBubbles(force: Boolean = false) {
        val root = rootEntity ?: return
        val idleModel = idleOrbModel ?: return
        val activeModel = activeOrbModel ?: return

        val sorted = when (sortOrder) {
            SortOrder.ALPHABETICAL -> latestApps.sortedBy { it.label.lowercase() }
            SortOrder.RECENT -> latestApps.sortedWith(
                compareByDescending<InstalledApp> { it.lastUsedMs }
                    .thenBy { it.label.lowercase() },
            )
        }

        pageCount = ConstellationLayout.pageCount(sorted.size)
        val safePage = currentPage.coerceIn(0, pageCount - 1)
        currentPage = safePage

        val openApps = sorted
            .filter { it.packageName in latestOpenPackages }
            .take(ConstellationLayout.HALO_MAX_ITEMS)
        val pageItems = ConstellationLayout.pageSlice(sorted, safePage)

        val signature = buildString {
            append(safePage).append('|').append(pageCount).append('|').append(sortOrder.name).append('|')
            openApps.forEach { append(it.packageName).append(',') }
            append('|')
            pageItems.forEach { append(it.packageName).append(',') }
        }
        updateControlPill()
        if (!force && signature == lastRenderedSignature) {
            return
        }
        lastRenderedSignature = signature

        clearBubbles()

        // Top halo arc for currently open/active apps.
        val haloSlots = ConstellationLayout.activeHaloSlots(openApps.size)
        openApps.forEachIndexed { idx, app ->
            spawnBubbleNode(
                root = root,
                app = app,
                slot = haloSlots[idx],
                isOpen = true,
                orbModel = activeModel,
            )
        }

        // Main 3x6 spherical constellation.
        val mainSlots = ConstellationLayout.mainGridSlots(pageItems.size)
        pageItems.forEachIndexed { idx, app ->
            val isOpen = app.packageName in latestOpenPackages
            spawnBubbleNode(
                root = root,
                app = app,
                slot = mainSlots[idx],
                isOpen = isOpen,
                orbModel = if (isOpen) activeModel else idleModel,
            )
        }

        Log.i(
            TAG,
            "Spawned ${activeNodes.size} holographic orbs (halo=${openApps.size}, grid=${pageItems.size}, page=${safePage + 1}/$pageCount)",
        )
    }

    private fun spawnBubbleNode(
        root: Entity,
        app: InstalledApp,
        slot: ConstellationSlot,
        isOpen: Boolean,
        orbModel: GltfModel,
    ) {
        val homePose = slot.pose.toXrPose()
        val anchor = Entity.create(
            session = session,
            name = "bubble_${app.packageName}_${if (slot.isActiveHalo) "halo" else "grid"}",
            pose = homePose,
            parent = root,
        )

        // Single GLTF orb entity per bubble to halve SceneCore entity + component overhead.
        val orbEntity = GltfModelEntity.create(session, orbModel, Pose.Identity, anchor)

        val faceView = BubbleFaceView(activity, app, isOpen)
        loadAppIconAsync(app.packageName, faceView)

        val facePanel = PanelEntity.create(
            session = session,
            view = faceView,
            dimensions = FloatSize2d(BUBBLE_FACE_SIZE_M, BUBBLE_FACE_SIZE_M),
            name = "face_${app.packageName}",
            pose = Pose(Vector3(0f, 0f, BUBBLE_FACE_Z_OFFSET_M), Quaternion.Identity),
            parent = anchor,
        )
        runCatching { facePanel.cornerRadius = BUBBLE_FACE_SIZE_M * 0.5f }

        val detector = GrabLaunchDetector()
        val node = BubbleNode(
            packageName = app.packageName,
            homePose = homePose,
            anchor = anchor,
            orbEntity = orbEntity,
            facePanel = facePanel,
            faceView = faceView,
            detector = detector,
        )

        // Hover highlight & quick pinch-tap on the 3D orb.
        val interactable = InteractableComponent.create(session, mainExecutor) { event ->
            handleOrbInputEvent(node, app, event)
        }
        orbEntity.addComponent(interactable)

        // Physical reach-out-and-grab drag using custom movable listener.
        val moveListener = object : EntityMoveListener {
            override fun onMoveStart(
                entity: Entity,
                initialInputRay: Ray,
                initialPose: Pose,
                initialScale: Float,
                initialParent: Entity,
            ) {
                val tr = node.detector.onGrabStart(node.homePose.translation.toVec3(), SystemClock.uptimeMillis())
                applyVisualState(node, tr.state)
                setStatus("Pull ${app.label} closer to launch")
            }

            override fun onMoveUpdate(
                entity: Entity,
                currentInputRay: Ray,
                currentPose: Pose,
                currentScale: Float,
            ) {
                node.anchor.setPose(currentPose, Space.PARENT)
                val tr = node.detector.onMove(currentPose.translation.toVec3())
                applyVisualState(node, tr.state)
                if (tr.state == BubbleGrabState.ARMED_TO_LAUNCH) {
                    setStatus("Release to launch ${app.label}")
                }
            }

            override fun onMoveEnd(
                entity: Entity,
                finalInputRay: Ray,
                finalPose: Pose,
                finalScale: Float,
                updatedParent: Entity?,
            ) {
                val tr = node.detector.onRelease(finalPose.translation.toVec3(), SystemClock.uptimeMillis())
                node.anchor.setPose(node.homePose, Space.PARENT)
                applyVisualState(node, BubbleGrabState.IDLE)
                if (tr.shouldLaunch) {
                    setStatus("Launching ${app.label}…")
                    onLaunchApp(app.packageName)
                } else {
                    setStatus("Reach out & grab an orb to launch")
                }
            }
        }
        val movable = MovableComponent.createCustomMovable(
            session = session,
            scaleInZ = false,
            executor = mainExecutor,
            entityMoveListener = moveListener,
        )
        anchor.addComponent(movable)

        activeNodes.add(node)
    }

    private fun loadAppIconAsync(packageName: String, faceView: BubbleFaceView) {
        val cached = iconCache[packageName]
        if (cached != null) {
            faceView.setIcon(cached)
            return
        }
        scope.launch {
            val drawable = withContext(Dispatchers.IO) {
                runCatching { activity.packageManager.getApplicationIcon(packageName) }.getOrNull()
            }
            if (drawable != null && !disposed) {
                iconCache[packageName] = drawable
                faceView.setIcon(drawable)
            }
        }
    }

    private fun handleOrbInputEvent(node: BubbleNode, app: InstalledApp, event: InputEvent) {
        when (event.action) {
            InputEvent.Action.HOVER_ENTER -> {
                val tr = node.detector.onHoverEnter()
                applyVisualState(node, tr.state)
            }
            InputEvent.Action.HOVER_EXIT -> {
                val tr = node.detector.onHoverExit()
                applyVisualState(node, tr.state)
            }
            InputEvent.Action.DOWN -> {
                val pos = node.anchor.getPose(Space.PARENT).translation.toVec3()
                val tr = node.detector.onGrabStart(pos, SystemClock.uptimeMillis())
                applyVisualState(node, tr.state)
            }
            InputEvent.Action.UP -> {
                val pos = node.anchor.getPose(Space.PARENT).translation.toVec3()
                val tr = node.detector.onRelease(pos, SystemClock.uptimeMillis())
                node.anchor.setPose(node.homePose, Space.PARENT)
                applyVisualState(node, BubbleGrabState.IDLE)
                if (tr.shouldLaunch) {
                    setStatus("Launching ${app.label}…")
                    onLaunchApp(app.packageName)
                }
            }
            InputEvent.Action.CANCEL -> {
                node.detector.reset()
                node.anchor.setPose(node.homePose, Space.PARENT)
                applyVisualState(node, BubbleGrabState.IDLE)
            }
            else -> {}
        }
    }

    private fun applyVisualState(node: BubbleNode, state: BubbleGrabState) {
        if (node.lastState == state) return
        node.lastState = state
        node.faceView.updateVisualState(state)
        val targetScale = when (state) {
            BubbleGrabState.IDLE -> 1.0f
            BubbleGrabState.HOVERED -> 1.12f
            BubbleGrabState.GRABBED -> 1.16f
            BubbleGrabState.ARMED_TO_LAUNCH -> 1.28f
        }
        node.anchor.setScale(targetScale, Space.PARENT)
    }

    private fun spawnControlPill(root: Entity) {
        val pillPose = ConstellationLayout.controlPillPose().toXrPose()
        val pillView = ControlPillView(
            context = activity,
            onPrevPage = {
                if (currentPage > 0) {
                    currentPage -= 1
                    rebuildBubbles()
                }
            },
            onNextPage = {
                if (currentPage < pageCount - 1) {
                    currentPage += 1
                    rebuildBubbles()
                }
            },
            onToggleSort = {
                sortOrder = if (sortOrder == SortOrder.ALPHABETICAL) {
                    SortOrder.RECENT
                } else {
                    SortOrder.ALPHABETICAL
                }
                rebuildBubbles()
            },
            onRefresh = {
                setStatus("Refreshing holographic orbs…")
                onRefreshApps()
            },
            onOpenAccessibility = onOpenAccessibilitySettings,
            onOpenUsage = onOpenUsageSettings,
        )
        controlPillView = pillView
        updateControlPill()

        controlPillEntity = PanelEntity.create(
            session = session,
            view = pillView,
            pixelDimensions = IntSize2d(780, 128),
            name = "AuraHoloControlPill",
            pose = pillPose,
            parent = root,
        ).also {
            runCatching { it.cornerRadius = 0.04f }
        }
    }

    private fun setStatus(message: String) {
        if (statusMessage == message) return
        statusMessage = message
        updateControlPill()
    }

    private fun updateControlPill() {
        controlPillView?.update(
            page = currentPage,
            pageCount = pageCount,
            sortOrder = sortOrder,
            statusMessage = statusMessage,
            handTrackingActive = handTrackingActive,
        )
    }

    private fun tryEnableHandTracking() {
        val granted = ContextCompat.checkSelfPermission(
            activity,
            MainActivity.PERMISSION_HAND_TRACKING,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            Log.i(TAG, "HAND_TRACKING permission not granted yet; ray/pinch components still active")
            return
        }
        runCatching {
            val result = session.configure(session.config.copy(handTracking = HandTrackingMode.BOTH))
            if (result is SessionConfigureSuccess) {
                handTrackingActive = true
                updateControlPill()
                Log.i(TAG, "Enabled ARCore HandTrackingMode.BOTH for direct-reach proximity")
                observeHand(Hand.left(session), "left")
                observeHand(Hand.right(session), "right")
            } else {
                Log.w(TAG, "HandTrackingMode.BOTH configure result: $result")
            }
        }.onFailure {
            Log.w(TAG, "Hand tracking unavailable on this runtime", it)
        }
    }

    private fun observeHand(hand: Hand?, side: String) {
        if (hand == null) return
        val job = scope.launch {
            activity.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                var activeNode: BubbleNode? = null
                var hoveredNode: BubbleNode? = null
                var isPinching = false

                hand.state.collect { state ->
                    if (disposed || state.trackingState != TrackingState.TRACKING) {
                        activeNode?.let {
                            it.detector.reset()
                            it.anchor.setPose(it.homePose, Space.PARENT)
                            applyVisualState(it, BubbleGrabState.IDLE)
                        }
                        hoveredNode?.let {
                            if (it.detector.state == BubbleGrabState.HOVERED) {
                                applyVisualState(it, it.detector.onHoverExit().state)
                            }
                        }
                        activeNode = null
                        hoveredNode = null
                        isPinching = false
                        return@collect
                    }

                    val joints = state.handJoints
                    val indexPose = joints[HandJointType.INDEX_TIP] ?: return@collect
                    val thumbPose = joints[HandJointType.THUMB_TIP] ?: return@collect
                    val indexVec = indexPose.translation.toVec3()
                    val thumbVec = thumbPose.translation.toVec3()
                    val pinchDist = indexVec.distanceTo(thumbVec)
                    val pinchMid = Vec3(
                        (indexVec.x + thumbVec.x) * 0.5f,
                        (indexVec.y + thumbVec.y) * 0.5f,
                        (indexVec.z + thumbVec.z) * 0.5f,
                    )

                    val held = activeNode
                    if (held != null && isPinching) {
                        if (pinchDist > PINCH_OPEN_M) {
                            val tr = held.detector.onRelease(pinchMid, SystemClock.uptimeMillis())
                            held.anchor.setPose(held.homePose, Space.PARENT)
                            applyVisualState(held, BubbleGrabState.IDLE)
                            isPinching = false
                            activeNode = null
                            if (tr.shouldLaunch) {
                                Log.i(TAG, "Bare-hand ($side) grab launched ${held.packageName}")
                                onLaunchApp(held.packageName)
                            }
                        } else {
                            held.anchor.setPose(Pose(pinchMid.toXrVector3(), held.homePose.rotation), Space.PARENT)
                            val tr = held.detector.onMove(pinchMid)
                            applyVisualState(held, tr.state)
                        }
                        return@collect
                    }

                    // Proximity hover check when reaching bare hand near an orb.
                    val nearest = activeNodes.minByOrNull {
                        it.homePose.translation.toVec3().distanceTo(pinchMid)
                    } ?: return@collect
                    val dist = nearest.homePose.translation.toVec3().distanceTo(pinchMid)
                    if (dist <= HAND_PROXIMITY_M) {
                        if (hoveredNode != null && hoveredNode !== nearest && hoveredNode?.detector?.state == BubbleGrabState.HOVERED) {
                            hoveredNode?.let { applyVisualState(it, it.detector.onHoverExit().state) }
                        }
                        if (pinchDist < PINCH_CLOSE_M && !isPinching) {
                            isPinching = true
                            activeNode = nearest
                            hoveredNode = null
                            val tr = nearest.detector.onGrabStart(nearest.homePose.translation.toVec3(), SystemClock.uptimeMillis())
                            applyVisualState(nearest, tr.state)
                        } else if (nearest.detector.state == BubbleGrabState.IDLE) {
                            hoveredNode = nearest
                            applyVisualState(nearest, nearest.detector.onHoverEnter().state)
                        }
                    } else {
                        if (hoveredNode?.detector?.state == BubbleGrabState.HOVERED) {
                            hoveredNode?.let { applyVisualState(it, it.detector.onHoverExit().state) }
                            hoveredNode = null
                        }
                    }
                }
            }
        }
        handJobs.add(job)
    }

    private fun clearBubbles() {
        for (node in activeNodes) {
            runCatching { node.facePanel.parent = null }
            runCatching { node.orbEntity.parent = null }
            runCatching { node.anchor.parent = null }
        }
        activeNodes.clear()
    }

    fun refresh() {
        rebuildBubbles(force = true)
    }

    fun dispose() {
        disposed = true
        observeJob?.cancel()
        observeJob = null
        handJobs.forEach { it.cancel() }
        handJobs.clear()
        clearBubbles()
        runCatching { controlPillEntity?.parent = null }
        controlPillEntity = null
        controlPillView = null
        runCatching { rootEntity?.parent = null }
        rootEntity = null
    }

    private fun SpatialPose.toXrPose(): Pose = Pose(
        translation = Vector3(position.x, position.y, position.z),
        rotation = Quaternion(rotation.x, rotation.y, rotation.z, rotation.w),
    )

    private fun Vector3.toVec3(): Vec3 = Vec3(x, y, z)
    private fun Vec3.toXrVector3(): Vector3 = Vector3(x, y, z)
}

/**
 * Lightweight native-View circular glass badge for an app orb face.
 */
private class BubbleFaceView(
    context: Context,
    private val app: InstalledApp,
    private val isOpen: Boolean,
) : LinearLayout(context) {

    private val ringDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Color.argb(0x88, 0x10, 0x1C, 0x30))
        setStroke(4, if (isOpen) Color.parseColor("#FF3CE6B8") else Color.parseColor("#AA66B8FF"))
    }
    private val iconView: ImageView
    private val fallbackInitial: TextView
    private val labelView: TextView

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        background = ringDrawable
        val pad = dp(12)
        setPadding(pad, pad, pad, pad)

        val iconSize = dp(72)
        iconView = ImageView(context).apply {
            layoutParams = LayoutParams(iconSize, iconSize)
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = GONE
        }
        fallbackInitial = TextView(context).apply {
            layoutParams = LayoutParams(iconSize, iconSize)
            gravity = Gravity.CENTER
            text = app.label.take(1).uppercase()
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(0x66, 0x3B, 0x82, 0xF6))
            }
        }
        labelView = TextView(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
            }
            gravity = Gravity.CENTER
            text = app.label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        addView(iconView)
        addView(fallbackInitial)
        addView(labelView)
    }

    fun setIcon(drawable: Drawable) {
        iconView.setImageDrawable(drawable)
        iconView.visibility = VISIBLE
        fallbackInitial.visibility = GONE
    }

    fun updateVisualState(state: BubbleGrabState) {
        val ringColor = when {
            state == BubbleGrabState.ARMED_TO_LAUNCH -> Color.parseColor("#FF3FFFD4")
            state == BubbleGrabState.GRABBED -> Color.parseColor("#FF7BE8FF")
            state == BubbleGrabState.HOVERED -> Color.parseColor("#FFA2D9FF")
            isOpen -> Color.parseColor("#FF3CE6B8")
            else -> Color.parseColor("#AA66B8FF")
        }
        val bgColor = when (state) {
            BubbleGrabState.ARMED_TO_LAUNCH -> Color.argb(0xB8, 0x0E, 0x3D, 0x38)
            BubbleGrabState.GRABBED -> Color.argb(0xAA, 0x16, 0x33, 0x4D)
            BubbleGrabState.HOVERED -> Color.argb(0x9C, 0x14, 0x29, 0x42)
            BubbleGrabState.IDLE -> Color.argb(0x88, 0x10, 0x1C, 0x30)
        }
        val strokePx = if (state == BubbleGrabState.ARMED_TO_LAUNCH) dp(4) else dp(2)
        ringDrawable.setColor(bgColor)
        ringDrawable.setStroke(strokePx, ringColor)

        if (state == BubbleGrabState.ARMED_TO_LAUNCH) {
            labelView.text = "Release!"
            labelView.setTextColor(Color.parseColor("#FF5CFFE0"))
        } else {
            labelView.text = app.label
            labelView.setTextColor(Color.WHITE)
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()
}

/**
 * Lightweight native-View dark glass lower control pill.
 */
private class ControlPillView(
    context: Context,
    onPrevPage: () -> Unit,
    onNextPage: () -> Unit,
    onToggleSort: () -> Unit,
    onRefresh: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onOpenUsage: () -> Unit,
) : LinearLayout(context) {

    private val statusText: TextView
    private val pageText: TextView
    private val sortButton: TextView

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(36).toFloat()
            setColor(Color.argb(0xCC, 0x0D, 0x16, 0x26))
            setStroke(dp(2), Color.parseColor("#AA4EC9FF"))
        }
        setPadding(dp(20), dp(10), dp(20), dp(10))

        statusText = TextView(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            }
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#FFD6F1FF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        addView(statusText)

        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }

        row.addView(makeButton("◀", onPrevPage))
        pageText = TextView(context).apply {
            layoutParams = LayoutParams(dp(64), LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(6)
                marginEnd = dp(6)
            }
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            text = "1 / 1"
        }
        row.addView(pageText)
        row.addView(makeButton("▶", onNextPage))
        sortButton = makeButton("A–Z", onToggleSort)
        row.addView(sortButton)
        row.addView(makeButton("↻", onRefresh))
        row.addView(makeButton("2×Home", onOpenAccessibility))
        row.addView(makeButton("Usage", onOpenUsage))

        addView(row)
    }

    fun update(
        page: Int,
        pageCount: Int,
        sortOrder: SortOrder,
        statusMessage: String,
        handTrackingActive: Boolean,
    ) {
        statusText.text = statusMessage + if (handTrackingActive) " • Hands On" else ""
        pageText.text = "${page + 1} / $pageCount"
        sortButton.text = if (sortOrder == SortOrder.ALPHABETICAL) "A–Z" else "Recent"
    }

    private fun makeButton(label: String, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(20).toFloat()
                setColor(Color.parseColor("#FF1E324F"))
                setStroke(dp(1), Color.parseColor("#8864C8FF"))
            }
            setPadding(dp(14), dp(7), dp(14), dp(7))
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(5)
                marginEnd = dp(5)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()
}
