package com.charli.auraxrlauncher.immersive.spatial

import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleCoroutineScope
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.findViewTreeViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.findViewTreeSavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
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
import com.charli.auraxrlauncher.immersive.data.AppStateRepository
import com.charli.auraxrlauncher.immersive.model.InstalledApp
import com.charli.auraxrlauncher.immersive.model.SortOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.sqrt

/**
 * Renders the enhanced app launcher as real-space 3D holographic orbs using
 * Jetpack XR SceneCore (`GltfModelEntity` + borderless circular `PanelEntity`),
 * `InteractableComponent`, `MovableComponent.createCustomMovable`, and optional
 * ARCore bare-hand proximity tracking.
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
    }

    private data class BubbleUiState(
        val visualState: MutableState<BubbleGrabState> = mutableStateOf(BubbleGrabState.IDLE),
        val isOpen: MutableState<Boolean> = mutableStateOf(false),
    )

    private class BubbleNode(
        val packageName: String,
        val homePose: Pose,
        val anchor: Entity,
        val idleOrb: GltfModelEntity,
        val activeOrb: GltfModelEntity,
        val facePanel: PanelEntity,
        val detector: GrabLaunchDetector,
        val uiState: BubbleUiState,
    )

    private val mainExecutor = activity.mainExecutor
    private var rootEntity: Entity? = null
    private var controlPillEntity: PanelEntity? = null
    private var idleOrbModel: GltfModel? = null
    private var activeOrbModel: GltfModel? = null
    private val activeNodes = mutableListOf<BubbleNode>()

    private var currentPageState = mutableStateOf(0)
    private var pageCountState = mutableStateOf(1)
    private var sortOrderState = mutableStateOf(SortOrder.ALPHABETICAL)
    private var statusMessageState = mutableStateOf("Reach out & grab an orb to launch")
    private var handTrackingActiveState = mutableStateOf(false)

    private var latestApps: List<InstalledApp> = emptyList()
    private var latestOpenPackages: Set<String> = emptySet()

    private var observeJob: Job? = null
    private var handJob: Job? = null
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

                // Wait briefly / react to capabilities so 3D content attaches once Full Space is ready.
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
            statusMessageState.value = "XR scene init error: ${t.message}"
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

    private fun rebuildBubbles() {
        val root = rootEntity ?: return
        val idleModel = idleOrbModel ?: return
        val activeModel = activeOrbModel ?: return

        clearBubbles()

        val sorted = when (sortOrderState.value) {
            SortOrder.ALPHABETICAL -> latestApps.sortedBy { it.label.lowercase() }
            SortOrder.RECENT -> latestApps.sortedWith(
                compareByDescending<InstalledApp> { it.lastUsedMs }
                    .thenBy { it.label.lowercase() },
            )
        }

        val pageCount = ConstellationLayout.pageCount(sorted.size)
        pageCountState.value = pageCount
        val safePage = currentPageState.value.coerceIn(0, pageCount - 1)
        if (safePage != currentPageState.value) {
            currentPageState.value = safePage
        }

        // Top halo arc for currently open/active apps.
        val openApps = sorted.filter { it.packageName in latestOpenPackages }.take(ConstellationLayout.HALO_MAX_ITEMS)
        val haloSlots = ConstellationLayout.activeHaloSlots(openApps.size)
        openApps.forEachIndexed { idx, app ->
            spawnBubbleNode(
                root = root,
                app = app,
                slot = haloSlots[idx],
                isOpen = true,
                idleModel = idleModel,
                activeModel = activeModel,
            )
        }

        // Main 3x6 spherical constellation.
        val pageItems = ConstellationLayout.pageSlice(sorted, safePage)
        val mainSlots = ConstellationLayout.mainGridSlots(pageItems.size)
        pageItems.forEachIndexed { idx, app ->
            spawnBubbleNode(
                root = root,
                app = app,
                slot = mainSlots[idx],
                isOpen = app.packageName in latestOpenPackages,
                idleModel = idleModel,
                activeModel = activeModel,
            )
        }

        Log.i(TAG, "Spawned ${activeNodes.size} holographic orbs (halo=${openApps.size}, grid=${pageItems.size}, page=${safePage + 1}/$pageCount)")
    }

    private fun spawnBubbleNode(
        root: Entity,
        app: InstalledApp,
        slot: ConstellationSlot,
        isOpen: Boolean,
        idleModel: GltfModel,
        activeModel: GltfModel,
    ) {
        val homePose = slot.pose.toXrPose()
        val anchor = Entity.create(
            session = session,
            name = "bubble_${app.packageName}_${if (slot.isActiveHalo) "halo" else "grid"}",
            pose = homePose,
            parent = root,
        )

        val idleOrb = GltfModelEntity.create(session, idleModel, Pose.Identity, anchor)
        val activeOrb = GltfModelEntity.create(session, activeModel, Pose.Identity, anchor)
        idleOrb.setEnabled(!isOpen)
        activeOrb.setEnabled(isOpen)

        val uiState = BubbleUiState(isOpen = mutableStateOf(isOpen))
        val faceView = createSpatialComposeHost {
            HolographicBubbleFace(
                context = activity,
                app = app,
                visualState = uiState.visualState.value,
                isOpen = uiState.isOpen.value,
            )
        }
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
            idleOrb = idleOrb,
            activeOrb = activeOrb,
            facePanel = facePanel,
            detector = detector,
            uiState = uiState,
        )

        // Hover highlight & quick pinch-tap on the 3D orb.
        val interactable = InteractableComponent.create(session, mainExecutor) { event ->
            handleOrbInputEvent(node, app, event)
        }
        idleOrb.addComponent(interactable)
        val activeInteractable = InteractableComponent.create(session, mainExecutor) { event ->
            handleOrbInputEvent(node, app, event)
        }
        activeOrb.addComponent(activeInteractable)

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
                statusMessageState.value = "Pull ${app.label} closer to launch"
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
                    statusMessageState.value = "Release to launch ${app.label}"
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
                    statusMessageState.value = "Launching ${app.label}…"
                    onLaunchApp(app.packageName)
                } else {
                    statusMessageState.value = "Reach out & grab an orb to launch"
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
                    statusMessageState.value = "Launching ${app.label}…"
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
        node.uiState.visualState.value = state
        val useActiveOrb = node.uiState.isOpen.value ||
            state == BubbleGrabState.HOVERED ||
            state == BubbleGrabState.ARMED_TO_LAUNCH
        node.idleOrb.setEnabled(!useActiveOrb)
        node.activeOrb.setEnabled(useActiveOrb)
        val targetScale = when (state) {
            BubbleGrabState.IDLE -> 1.0f
            BubbleGrabState.HOVERED -> 1.12f
            BubbleGrabState.GRABBED -> 1.16f
            BubbleGrabState.ARMED_TO_LAUNCH -> 1.26f
        }
        node.anchor.setScale(targetScale, Space.PARENT)
    }

    private fun spawnControlPill(root: Entity) {
        val pillPose = ConstellationLayout.controlPillPose().toXrPose()
        val pillView = createSpatialComposeHost {
            HolographicControlPill(
                page = currentPageState.value,
                pageCount = pageCountState.value,
                sortOrder = sortOrderState.value,
                statusMessage = statusMessageState.value,
                handTrackingActive = handTrackingActiveState.value,
                onPrevPage = {
                    if (currentPageState.value > 0) {
                        currentPageState.value -= 1
                        rebuildBubbles()
                    }
                },
                onNextPage = {
                    if (currentPageState.value < pageCountState.value - 1) {
                        currentPageState.value += 1
                        rebuildBubbles()
                    }
                },
                onToggleSort = {
                    sortOrderState.value = if (sortOrderState.value == SortOrder.ALPHABETICAL) {
                        SortOrder.RECENT
                    } else {
                        SortOrder.ALPHABETICAL
                    }
                    rebuildBubbles()
                },
                onRefresh = {
                    statusMessageState.value = "Refreshing holographic orbs…"
                    onRefreshApps()
                },
                onOpenAccessibility = onOpenAccessibilitySettings,
                onOpenUsage = onOpenUsageSettings,
            )
        }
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

    private fun createSpatialComposeHost(content: @Composable () -> Unit): View {
        val host = object : FrameLayout(activity) {
            override fun onAttachedToWindow() {
                attachViewTreeOwners(this)
                var ancestor = parent
                while (ancestor is View) {
                    attachViewTreeOwners(ancestor)
                    ancestor = ancestor.parent
                }
                super.onAttachedToWindow()
            }
        }
        host.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        attachViewTreeOwners(host)
        val composeView = ComposeView(activity).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            attachViewTreeOwners(this)
            setContent(content)
        }
        host.addView(
            composeView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        return host
    }

    private fun attachViewTreeOwners(view: View) {
        if (view.findViewTreeLifecycleOwner() == null) {
            view.setViewTreeLifecycleOwner(activity)
        }
        if (view.findViewTreeViewModelStoreOwner() == null) {
            view.setViewTreeViewModelStoreOwner(activity)
        }
        if (view.findViewTreeSavedStateRegistryOwner() == null) {
            view.setViewTreeSavedStateRegistryOwner(activity)
        }
    }

    private fun tryEnableHandTracking() {
        val granted = ContextCompat.checkSelfPermission(
            activity,
            com.charli.auraxrlauncher.immersive.MainActivity.PERMISSION_HAND_TRACKING,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            Log.i(TAG, "HAND_TRACKING permission not granted yet; ray/pinch components still active")
            return
        }
        runCatching {
            val result = session.configure(session.config.copy(handTracking = HandTrackingMode.BOTH))
            if (result is SessionConfigureSuccess) {
                handTrackingActiveState.value = true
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
        var activeNode: BubbleNode? = null
        var isPinching = false

        scope.launch {
            hand.state.collect { state ->
                if (disposed || state.trackingState != TrackingState.TRACKING) {
                    if (activeNode != null) {
                        activeNode?.detector?.reset()
                        activeNode?.let {
                            it.anchor.setPose(it.homePose, Space.PARENT)
                            applyVisualState(it, BubbleGrabState.IDLE)
                        }
                        activeNode = null
                    }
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
                    if (pinchDist < PINCH_CLOSE_M && !isPinching) {
                        isPinching = true
                        activeNode = nearest
                        val tr = nearest.detector.onGrabStart(nearest.homePose.translation.toVec3(), SystemClock.uptimeMillis())
                        applyVisualState(nearest, tr.state)
                    } else if (nearest.detector.state == BubbleGrabState.IDLE) {
                        applyVisualState(nearest, nearest.detector.onHoverEnter().state)
                    }
                } else if (nearest.detector.state == BubbleGrabState.HOVERED) {
                    applyVisualState(nearest, nearest.detector.onHoverExit().state)
                }
            }
        }
    }

    private fun clearBubbles() {
        for (node in activeNodes) {
            runCatching { node.facePanel.dispose() }
            runCatching { node.idleOrb.dispose() }
            runCatching { node.activeOrb.dispose() }
            runCatching { node.anchor.dispose() }
        }
        activeNodes.clear()
    }

    fun refresh() {
        rebuildBubbles()
    }

    fun dispose() {
        disposed = true
        observeJob?.cancel()
        handJob?.cancel()
        clearBubbles()
        runCatching { controlPillEntity?.dispose() }
        controlPillEntity = null
        runCatching { rootEntity?.dispose() }
        rootEntity = null
    }

    private fun SpatialPose.toXrPose(): Pose = Pose(
        translation = Vector3(position.x, position.y, position.z),
        rotation = Quaternion(rotation.x, rotation.y, rotation.z, rotation.w),
    )

    private fun Vector3.toVec3(): Vec3 = Vec3(x, y, z)
    private fun Vec3.toXrVector3(): Vector3 = Vector3(x, y, z)
}

@Composable
private fun HolographicBubbleFace(
    context: Context,
    app: InstalledApp,
    visualState: BubbleGrabState,
    isOpen: Boolean,
) {
    var icon by remember(app.packageName) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(app.packageName) {
        icon = withContext(Dispatchers.IO) {
            AppStateRepository.loadAppIcon(context, app.packageName)
        }
    }

    val ringColor = when {
        visualState == BubbleGrabState.ARMED_TO_LAUNCH -> Color(0xFF3FFFD4)
        visualState == BubbleGrabState.GRABBED -> Color(0xFF7BE8FF)
        visualState == BubbleGrabState.HOVERED -> Color(0xFFA2D9FF)
        isOpen -> Color(0xFF3CE6B8)
        else -> Color(0xAA66B8FF)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clip(CircleShape)
            .background(
                Brush.radialGradient(
                    colors = listOf(
                        Color(0x55224466),
                        Color(0x8810182A),
                    ),
                ),
            )
            .border(width = if (visualState == BubbleGrabState.ARMED_TO_LAUNCH) 4.dp else 2.dp, color = ringColor, shape = CircleShape)
            .padding(12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            val bmp = icon
            if (bmp != null) {
                Image(
                    bitmap = bmp,
                    contentDescription = app.label,
                    modifier = Modifier
                        .size(72.dp)
                        .clip(CircleShape),
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .background(Color(0x663B82F6)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = app.label.take(1).uppercase(),
                        color = Color.White,
                        fontSize = 30.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = if (visualState == BubbleGrabState.ARMED_TO_LAUNCH) "Release!" else app.label,
                color = if (visualState == BubbleGrabState.ARMED_TO_LAUNCH) Color(0xFF5CFFE0) else Color.White,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun HolographicControlPill(
    page: Int,
    pageCount: Int,
    sortOrder: SortOrder,
    statusMessage: String,
    handTrackingActive: Boolean,
    onPrevPage: () -> Unit,
    onNextPage: () -> Unit,
    onToggleSort: () -> Unit,
    onRefresh: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onOpenUsage: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(36.dp))
            .background(Color(0xCC0D1626))
            .border(1.5.dp, Color(0xAA4EC9FF), RoundedCornerShape(36.dp))
            .padding(horizontal = 22.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = statusMessage + if (handTrackingActive) " • Hands On" else "",
            color = Color(0xFFD6F1FF),
            fontSize = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(10.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PillButton("◀", onClick = onPrevPage)
            Text(
                text = "${page + 1} / $pageCount",
                color = Color.White,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.width(56.dp),
                textAlign = TextAlign.Center,
            )
            PillButton("▶", onClick = onNextPage)
            PillButton(if (sortOrder == SortOrder.ALPHABETICAL) "A–Z" else "Recent", onClick = onToggleSort)
            PillButton("↻", onClick = onRefresh)
            PillButton("2×Home", onClick = onOpenAccessibility)
            PillButton("Usage", onClick = onOpenUsage)
        }
    }
}

@Composable
private fun PillButton(label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(Color(0xFF1E324F))
            .border(1.dp, Color(0x8864C8FF), RoundedCornerShape(20.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}
