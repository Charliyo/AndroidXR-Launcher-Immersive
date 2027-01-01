package com.charli.auraxrlauncher.immersive.spatial

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.ToneGenerator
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
import androidx.xr.arcore.ArDevice
import androidx.xr.arcore.Hand
import androidx.xr.arcore.HandJointType
import androidx.xr.arcore.TrackingState
import androidx.xr.runtime.DeviceTrackingMode
import androidx.xr.runtime.HandTrackingMode
import androidx.xr.runtime.Session
import androidx.xr.runtime.SessionConfigureSuccess
import androidx.xr.runtime.math.FloatSize2d
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.GltfModel
import androidx.xr.scenecore.GltfModelEntity
import androidx.xr.scenecore.InputEvent
import androidx.xr.scenecore.InteractableComponent
import androidx.xr.scenecore.PanelEntity
import androidx.xr.scenecore.Space
import androidx.xr.scenecore.SpatialCapability
import androidx.xr.scenecore.SpatialEnvironment
import androidx.xr.scenecore.scene
import com.charli.auraxrlauncher.immersive.MainActivity
import com.charli.auraxrlauncher.immersive.data.AppStateRepository
import com.charli.auraxrlauncher.immersive.model.InstalledApp
import com.charli.auraxrlauncher.immersive.model.SortOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * 360-degree room-scale stereo VR app launcher using Jetpack XR SceneCore + ARCore.
 *
 * - Deep-space cosmic VR dome (`vr_dome_env.glb`) with `preferredPassthroughOpacity = 0f`
 *   (toggleable between VR and MR passthrough via the 3D `VR/MR` utility orb).
 * - Room-scale geodesic cage (`constellation_cage.glb`) centered around the user's head
 *   (`ArDevice`) and horizontal yaw, surrounded by 32 crystal orbs across 3 staggered rings
 *   plus 4 pokeable lower utility orbs (`VR/MR`, `Recenter`, `Layer`, `Sort`).
 * - Exact poke-to-launch alignment: `HandJointType.INDEX_TIP` is transformed from
 *   `PerceptionSpace` into `rootEntity` space, rendered with live 3D `finger_cursor.glb`
 *   spheres, and tested directly against the unified orb center (`facePanel` `0.092 m`
 *   seated inside the `r = 0.064 m` crystal orb at `z = +0.002 m`).
 */
class HolographicLauncherScene(
    private val activity: ComponentActivity,
    private val scope: LifecycleCoroutineScope,
    private val session: Session,
    private val onLaunchApp: (String) -> Unit,
    private val onOpenAppInfo: (String) -> Unit,
    private val onOpenQuickSettings: () -> Unit,
    private val onCloseAllApps: () -> Int,
    private val onRefreshApps: () -> Unit,
    private val onOpenAccessibilitySettings: () -> Unit,
    private val onOpenUsageSettings: () -> Unit,
) {
    companion object {
        private const val TAG = "AuraXRLauncherHolo"

        private const val ASSET_ORB_CYAN = "models/app_orb_cyan.glb"
        private const val ASSET_ORB_EMERALD = "models/app_orb_emerald.glb"
        private const val ASSET_ORB_VIOLET = "models/app_orb_violet.glb"
        private const val ASSET_ORB_AMBER = "models/app_orb_amber.glb"
        private const val ASSET_FINGER_CURSOR = "models/finger_cursor.glb"
        private const val ASSET_VR_DOME = "models/vr_dome_env.glb"
        private const val ASSET_CONSTELLATION_CAGE = "models/constellation_cage.glb"
        private const val ASSET_LASER_BEAM = "models/laser_beam.glb"
        private const val ASSET_LASER_RETICLE = "models/laser_reticle.glb"

        private const val BUBBLE_FACE_SIZE_M = 0.092f
        private const val BUBBLE_FACE_Z_OFFSET_M = 0.002f
        private const val POKE_PUSH_MAX_M = 0.025f
        private const val DEFAULT_LASER_LENGTH_M = 0.85f
        private const val LASER_HIT_RADIUS_M = 0.088f
        private const val PINCH_PREVIEW_MS = 250L
        private const val PINCH_LONG_PRESS_MS = 650L
        private const val MANUAL_PANEL_WIDTH_M = 0.62f
        private const val MANUAL_PANEL_HEIGHT_M = 0.145f
        private const val MANUAL_PANEL_RADIUS_M = 0.60f
        private const val MANUAL_PANEL_ELEV_DEG = -25f
        private val LASER_ORIGIN_IN_ROOT = Vec3(0.11f, -0.20f, -0.06f)

        private val iconCache = ConcurrentHashMap<String, Drawable>()
    }

    private data class LoadedModels(
        val cyan: GltfModel,
        val emerald: GltfModel,
        val violet: GltfModel,
        val amber: GltfModel,
        val fingerCursor: GltfModel,
        val vrDome: GltfModel,
        val cage: GltfModel,
        val laserBeam: GltfModel,
        val laserReticle: GltfModel,
    )

    private class OrbNode(
        val id: String,
        val packageName: String?,
        val label: String,
        var homePos: Vec3,
        var homePose: Pose,
        var outwardDir: Vec3,
        val anchor: Entity,
        val orbEntity: GltfModelEntity,
        val facePanel: PanelEntity,
        val faceView: BubbleFaceView,
        var detector: PokeLaunchDetector,
        val accentColor: Int,
        var baseScale: Float = 1.0f,
        val onTrigger: () -> Unit,
        var lastState: PokeState = PokeState.IDLE,
        var lastDepth: Float = -1f,
        var hoveredByRay: Boolean = false,
        var hoveredByLaser: Boolean = false,
        var isSelectedForEdit: Boolean = false,
        var pinchHoldJob: Job? = null,
        var pinchLongPressTriggered: Boolean = false,
    )

    private val mainExecutor = activity.mainExecutor
    private var rootEntity: Entity? = null
    private var cageEntity: GltfModelEntity? = null
    private var leftFingerCursor: GltfModelEntity? = null
    private var rightFingerCursor: GltfModelEntity? = null
    private var laserBeamEntity: GltfModelEntity? = null
    private var laserReticleEntity: GltfModelEntity? = null
    private var models: LoadedModels? = null
    private var puckLaserController: PuckLaserController? = null
    private var currentLaserDir: Vec3 = Vec3(0f, 0f, -1f)
    private var currentLaserHitNode: OrbNode? = null
    private var laserActive = false

    private var manualEditPanel: PanelEntity? = null
    private var manualEditPanelView: ManualEditPanelView? = null
    private var manualTransforms: Map<String, ManualOrbTransform> = emptyMap()
    private var manualEditMode = false
    private var selectedEditPackage: String? = null
    private var aimMoveActive = false
    private var swapArmed = false
    private var lastResetTapMs = 0L
    private var closeAllFeedbackJob: Job? = null
    private var lastAimSaveMs = 0L

    private val appNodes = mutableListOf<OrbNode>()
    private val utilityNodes = mutableListOf<OrbNode>()

    private var vrModeEnabled = true
    private var currentPage = 0
    private var pageCount = 1
    private var sortOrder = SortOrder.ALPHABETICAL
    private var hasAutoCentered = false

    private var latestApps: List<InstalledApp> = emptyList()
    private var latestOpenPackages: Set<String> = emptySet()
    private var lastRenderedSignature: String? = null

    private var leftTipInRoot: Vec3? = null
    private var rightTipInRoot: Vec3? = null

    private var observeJob: Job? = null
    private val trackingJobs = mutableListOf<Job>()
    private var toneGenerator: ToneGenerator? = null
    private var initialized = false
    private var disposed = false

    fun start() {
        if (initialized || disposed) return
        initialized = true
        scope.launch {
            try {
                session.scene.requestFullSpaceMode()
                Log.i(TAG, "Requested Full Space mode for 360-degree VR orb launcher")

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
            val loaded = loadAllModels()
            models = loaded
            Log.i(TAG, "Loaded all 7 procedural 3D VR GLB models")

            val root = Entity.create(
                session = session,
                name = "AuraHoloVrConstellationRoot",
                pose = Pose.Identity,
                parent = session.scene.activitySpace,
            )
            rootEntity = root

            // Hide the flat main panel window so the entire experience is 360-degree room-scale VR.
            runCatching {
                session.scene.mainPanelEntity.setEnabled(false)
            }.onFailure {
                Log.w(TAG, "Could not hide mainPanelEntity", it)
            }

            cageEntity = GltfModelEntity.create(session, loaded.cage, Pose.Identity, root)

            leftFingerCursor = GltfModelEntity.create(session, loaded.fingerCursor, Pose.Identity, root).also {
                it.setEnabled(false)
            }
            rightFingerCursor = GltfModelEntity.create(session, loaded.fingerCursor, Pose.Identity, root).also {
                it.setEnabled(false)
            }
            laserBeamEntity = GltfModelEntity.create(session, loaded.laserBeam, Pose.Identity, root).also {
                it.setEnabled(false)
            }
            laserReticleEntity = GltfModelEntity.create(session, loaded.laserReticle, Pose.Identity, root).also {
                it.setEnabled(false)
            }

            toneGenerator = runCatching {
                ToneGenerator(AudioManager.STREAM_NOTIFICATION, 55)
            }.getOrNull()

            sortOrder = ManualLayoutStore.loadSortOrder(activity)
            manualTransforms = ManualLayoutStore.loadLayout(activity)

            applyEnvironmentMode()
            tryConfigureTracking()
            spawnManualEditPanel()
            spawnUtilityOrbs()
            startObservingApps()
            startPuckLaser()
            Log.i(TAG, "Spawned 3D puck laser beam + reticle + manual edit panel (sort=$sortOrder)")
        } catch (t: Throwable) {
            Log.e(TAG, "setupSpatialScene failed", t)
        }
    }

    private suspend fun loadAllModels(): LoadedModels {
        val rawBytes = withContext(Dispatchers.IO) {
            listOf(
                ASSET_ORB_CYAN,
                ASSET_ORB_EMERALD,
                ASSET_ORB_VIOLET,
                ASSET_ORB_AMBER,
                ASSET_FINGER_CURSOR,
                ASSET_VR_DOME,
                ASSET_CONSTELLATION_CAGE,
                ASSET_LASER_BEAM,
                ASSET_LASER_RETICLE,
            ).associateWith { assetPath ->
                activity.assets.open(assetPath).use { it.readBytes() }
            }
        }
        // Impress JNI requires GltfModel.create(...) to execute on the main/UI thread.
        suspend fun createOnMain(assetPath: String): GltfModel =
            GltfModel.create(session, rawBytes.getValue(assetPath), assetPath)

        return LoadedModels(
            cyan = createOnMain(ASSET_ORB_CYAN),
            emerald = createOnMain(ASSET_ORB_EMERALD),
            violet = createOnMain(ASSET_ORB_VIOLET),
            amber = createOnMain(ASSET_ORB_AMBER),
            fingerCursor = createOnMain(ASSET_FINGER_CURSOR),
            vrDome = createOnMain(ASSET_VR_DOME),
            cage = createOnMain(ASSET_CONSTELLATION_CAGE),
            laserBeam = createOnMain(ASSET_LASER_BEAM),
            laserReticle = createOnMain(ASSET_LASER_RETICLE),
        )
    }

    private fun applyEnvironmentMode() {
        val loaded = models ?: return
        runCatching {
            if (vrModeEnabled) {
                session.scene.spatialEnvironment.preferredSpatialEnvironment =
                    SpatialEnvironment.SpatialEnvironmentPreference(
                        imageBasedLightingAsset = null,
                        geometry = loaded.vrDome,
                    )
                session.scene.spatialEnvironment.preferredPassthroughOpacity = 0.0f
                Log.i(TAG, "Entered full stereo VR cosmic dome mode (passthrough=0.0)")
            } else {
                session.scene.spatialEnvironment.preferredSpatialEnvironment = null
                session.scene.spatialEnvironment.preferredPassthroughOpacity = 1.0f
                Log.i(TAG, "Entered MR passthrough mode (passthrough=1.0)")
            }
        }.onFailure {
            Log.w(TAG, "SpatialEnvironment preference unavailable", it)
        }
        updateUtilityLabels()
    }

    private fun tryConfigureTracking() {
        val handGranted = ContextCompat.checkSelfPermission(
            activity,
            MainActivity.PERMISSION_HAND_TRACKING,
        ) == PackageManager.PERMISSION_GRANTED
        val headGranted = ContextCompat.checkSelfPermission(
            activity,
            MainActivity.PERMISSION_HEAD_TRACKING,
        ) == PackageManager.PERMISSION_GRANTED

        var configuredHands = false
        var configuredDevice = false

        if (handGranted) {
            runCatching {
                val res = session.configure(
                    session.config.copy(
                        handTracking = HandTrackingMode.BOTH,
                        deviceTracking = DeviceTrackingMode.SPATIAL_LAST_KNOWN,
                    ),
                )
                if (res is SessionConfigureSuccess) {
                    configuredHands = true
                    configuredDevice = true
                    Log.i(TAG, "Configured HandTrackingMode.BOTH + DeviceTrackingMode.SPATIAL_LAST_KNOWN")
                } else {
                    Log.w(TAG, "Combined tracking config returned $res; falling back to HandTrackingMode.BOTH")
                }
            }.onFailure {
                Log.w(TAG, "Combined tracking config failed; falling back to HandTrackingMode.BOTH", it)
            }

            if (!configuredHands) {
                runCatching {
                    val res = session.configure(session.config.copy(handTracking = HandTrackingMode.BOTH))
                    if (res is SessionConfigureSuccess) {
                        configuredHands = true
                        Log.i(TAG, "Configured HandTrackingMode.BOTH")
                    } else {
                        Log.w(TAG, "HandTrackingMode.BOTH configure result: $res")
                    }
                }.onFailure {
                    Log.w(TAG, "Hand tracking unavailable on this runtime", it)
                }
            }
        } else {
            Log.i(TAG, "HAND_TRACKING permission not granted yet; ray/click launch remains active")
        }

        if (!configuredDevice && headGranted) {
            runCatching {
                val res = session.configure(session.config.copy(deviceTracking = DeviceTrackingMode.SPATIAL_LAST_KNOWN))
                configuredDevice = res is SessionConfigureSuccess
                Log.i(TAG, "DeviceTrackingMode.SPATIAL_LAST_KNOWN configure result: $res")
            }.onFailure {
                Log.w(TAG, "Device tracking unavailable on this runtime", it)
            }
        }

        if (configuredDevice || headGranted) {
            observeHeadPoseForInitialCenter()
        }
        if (configuredHands) {
            observeHand(Hand.left(session), isLeft = true)
            observeHand(Hand.right(session), isLeft = false)
        }
    }

    private fun observeHeadPoseForInitialCenter() {
        val job = scope.launch {
            runCatching {
                val arDevice = ArDevice.getInstance(session)
                activity.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    arDevice.state.collect { state ->
                        if (disposed || hasAutoCentered || state.trackingState != TrackingState.TRACKING) {
                            return@collect
                        }
                        if (recenterToHeadPose(state.devicePose)) {
                            hasAutoCentered = true
                            Log.i(TAG, "Auto-centered 360 VR dome around user head pose")
                        }
                    }
                }
            }.onFailure {
                Log.w(TAG, "ArDevice head centering unavailable", it)
            }
        }
        trackingJobs.add(job)
    }

    fun recenterToHead() {
        puckLaserController?.recenter()
        runCatching {
            val arDevice = ArDevice.getInstance(session)
            val state = arDevice.state.value
            if (state.trackingState == TrackingState.TRACKING && recenterToHeadPose(state.devicePose)) {
                playConfirmTone()
                Log.i(TAG, "Recentered 360 VR dome to current head pose")
            } else {
                rootEntity?.setPose(Pose.Identity, Space.PARENT)
                Log.i(TAG, "Recentered 360 VR dome to ActivitySpace origin (head pose unavailable)")
            }
        }.onFailure {
            rootEntity?.setPose(Pose.Identity, Space.PARENT)
            Log.w(TAG, "Recenter fallback to origin", it)
        }
    }

    private fun recenterToHeadPose(devicePoseInPerception: Pose): Boolean {
        val root = rootEntity ?: return false
        return runCatching {
            val headInActivity = session.scene.perceptionSpace.transformPoseTo(
                devicePoseInPerception,
                session.scene.activitySpace,
            )
            // Extract horizontal yaw only so the geodesic sphere stays level with gravity.
            val q = headInActivity.rotation
            val fx = 2f * (q.x * q.z + q.w * q.y) * -1f
            val fz = (1f - 2f * (q.x * q.x + q.y * q.y)) * -1f
            val yawRad = atan2(-fx, -fz)
            val halfYaw = yawRad * 0.5f
            val yawOnly = Quaternion(0f, sin(halfYaw), 0f, cos(halfYaw))
            root.setPose(Pose(headInActivity.translation, yawOnly), Space.PARENT)
            true
        }.getOrElse {
            Log.w(TAG, "transformPoseTo failed during recenter", it)
            false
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
                rebuildAppOrbs()
            }
        }
    }

    private fun rebuildAppOrbs(force: Boolean = false) {
        val root = rootEntity ?: return
        val loaded = models ?: return

        val baseSorted = when (sortOrder) {
            SortOrder.ALPHABETICAL -> latestApps.sortedBy { it.label.lowercase() }
            SortOrder.RECENT -> latestApps.sortedWith(
                compareByDescending<InstalledApp> { it.lastUsedMs }
                    .thenBy { it.label.lowercase() },
            )
            SortOrder.MANUAL -> {
                val seeded = ManualLayoutMath.seedMissingApps(
                    existing = manualTransforms,
                    appsInDefaultOrder = latestApps.sortedBy { it.label.lowercase() }.map { it.packageName },
                )
                if (seeded != manualTransforms) {
                    manualTransforms = seeded
                    ManualLayoutStore.saveLayout(activity, manualTransforms)
                }
                latestApps.sortedWith(
                    compareBy<InstalledApp> { manualTransforms[it.packageName]?.orderIndex ?: Int.MAX_VALUE }
                        .thenBy { it.label.lowercase() },
                )
            }
        }

        // In Manual mode, preserve exact user ordering without pulling open apps to front.
        val ordered = if (sortOrder == SortOrder.MANUAL) {
            baseSorted
        } else {
            val openList = baseSorted.filter { it.packageName in latestOpenPackages }
            val closedList = baseSorted.filter { it.packageName !in latestOpenPackages }
            openList + closedList
        }

        pageCount = ConstellationLayout.pageCount(ordered.size)
        val safePage = currentPage.coerceIn(0, pageCount - 1)
        currentPage = safePage
        val pageItems = ConstellationLayout.pageSlice(ordered, safePage)

        val signature = buildString {
            append(safePage).append('|').append(pageCount).append('|').append(sortOrder.name).append('|')
            pageItems.forEach {
                append(it.packageName)
                append(if (it.packageName in latestOpenPackages) '*' else '.')
                if (sortOrder == SortOrder.MANUAL) {
                    val t = manualTransforms[it.packageName]
                    if (t != null) {
                        append(':').append(t.azimuthDeg).append(',').append(t.elevationDeg)
                            .append(',').append(t.radiusM).append(',').append(t.scale)
                    }
                }
                append(',')
            }
        }
        updateUtilityLabels()
        updateManualEditPanel()
        if (!force && signature == lastRenderedSignature) {
            return
        }
        lastRenderedSignature = signature

        clearNodes(appNodes)

        val slots = ConstellationLayout.surroundSlots(pageItems.size)
        pageItems.forEachIndexed { idx, app ->
            val isOpen = app.packageName in latestOpenPackages
            val (model, accentColor) = if (isOpen) {
                loaded.emerald to Color.parseColor("#FF3CE6B8")
            } else {
                when (idx % 3) {
                    0 -> loaded.cyan to Color.parseColor("#FF4EC9FF")
                    1 -> loaded.violet to Color.parseColor("#FFC084FF")
                    else -> loaded.amber to Color.parseColor("#FFFFB84D")
                }
            }
            val manualTransform = if (sortOrder == SortOrder.MANUAL) manualTransforms[app.packageName] else null
            val orbSlot = if (manualTransform != null) {
                ConstellationSlot(
                    indexInPage = idx,
                    ringIndex = 0,
                    slotInRing = idx,
                    azimuthDeg = manualTransform.azimuthDeg,
                    elevationDeg = manualTransform.elevationDeg,
                    isUtilityOrb = false,
                    pose = ConstellationLayout.sphericalPose(
                        radius = manualTransform.radiusM,
                        azimuthDeg = manualTransform.azimuthDeg,
                        elevationDeg = manualTransform.elevationDeg,
                    ),
                )
            } else {
                slots[idx]
            }
            val orbScale = manualTransform?.scale ?: 1.0f
            val node = spawnOrbNode(
                root = root,
                id = app.packageName,
                packageName = app.packageName,
                label = app.label,
                badgeText = app.label.take(1).uppercase(),
                slot = orbSlot,
                model = model,
                accentColor = accentColor,
                isOpen = isOpen,
                baseScale = orbScale,
                onTrigger = {
                    playConfirmTone()
                    onLaunchApp(app.packageName)
                },
            )
            node.isSelectedForEdit = (manualEditMode && app.packageName == selectedEditPackage)
            if (node.isSelectedForEdit) {
                applyVisualState(node, PokeState.PROXIMITY, 0f)
            }
            loadAppIconAsync(app.packageName, node.faceView)
            appNodes.add(node)
        }

        Log.i(
            TAG,
            "Spawned ${appNodes.size} 360-degree VR app orbs (sort=$sortOrder, layer=${safePage + 1}/$pageCount) + ${utilityNodes.size} utility orbs",
        )
    }

    private fun spawnManualEditPanel() {
        val root = rootEntity ?: return
        val panelView = ManualEditPanelView(
            context = activity,
            onToggleEdit = { toggleManualEditMode() },
            onToggleAimMove = { toggleAimMove() },
            onNudgeDistance = { delta -> nudgeSelectedOrbDistance(delta) },
            onNudgeScale = { factor -> nudgeSelectedOrbScale(factor) },
            onNudgeAngles = { dAz, dEl -> nudgeSelectedOrbAngles(dAz, dEl) },
            onToggleSwap = { toggleSwapMode() },
            onResetSelected = { handleResetManualAction() },
        )
        val pose = ConstellationLayout.sphericalPose(
            radius = MANUAL_PANEL_RADIUS_M,
            azimuthDeg = 0f,
            elevationDeg = MANUAL_PANEL_ELEV_DEG,
        ).toXrPose()
        val panel = PanelEntity.create(
            session = session,
            view = panelView,
            dimensions = FloatSize2d(MANUAL_PANEL_WIDTH_M, MANUAL_PANEL_HEIGHT_M),
            name = "manual_edit_panel",
            pose = pose,
            parent = root,
        )
        runCatching { panel.cornerRadius = 0.025f }
        panel.setEnabled(sortOrder == SortOrder.MANUAL)
        manualEditPanel = panel
        manualEditPanelView = panelView
        updateManualEditPanel()
    }

    private fun updateManualEditPanel() {
        val panel = manualEditPanel ?: return
        val view = manualEditPanelView ?: return
        val visible = sortOrder == SortOrder.MANUAL
        panel.setEnabled(visible)
        if (!visible) return

        val selPkg = selectedEditPackage
        val selApp = selPkg?.let { p -> latestApps.firstOrNull { it.packageName == p } }
        val selT = selPkg?.let { manualTransforms[it] }
        val status = when {
            !manualEditMode -> "Manual Mode — tap Edit to arrange"
            selApp == null || selT == null -> "Edit ON — tap an orb to select"
            aimMoveActive -> "◎ Aim & click to drop ${selApp.label} (${"%.2f".format(selT.radiusM)}m)"
            swapArmed -> "⇄ Tap 2nd orb to swap with ${selApp.label}"
            else -> "✎ ${selApp.label} · ${"%.2f".format(selT.radiusM)}m · ${"%.1f".format(selT.scale)}×"
        }
        view.updateState(
            editMode = manualEditMode,
            statusText = status,
            hasSelection = selApp != null,
            aimMoveActive = aimMoveActive,
            swapActive = swapArmed,
        )
    }

    private fun spawnUtilityOrbs() {
        val root = rootEntity ?: return
        val loaded = models ?: return
        clearNodes(utilityNodes)

        val slots = ConstellationLayout.utilityOrbSlots(6)
        val amber = Color.parseColor("#FFFFB84D")

        val specs = listOf(
            Triple("util_vr_mr", if (vrModeEnabled) "VR" else "MR", "◉") to {
                vrModeEnabled = !vrModeEnabled
                applyEnvironmentMode()
                playConfirmTone()
            },
            Triple("util_recenter", "Recenter", "◎") to {
                recenterToHead()
            },
            Triple("util_layer", "Layer ${currentPage + 1}/$pageCount", "⇄") to {
                if (pageCount > 1) {
                    currentPage = (currentPage + 1) % pageCount
                    rebuildAppOrbs()
                    playConfirmTone()
                }
            },
            Triple("util_sort", sortOrder.label, "⇅") to {
                sortOrder = sortOrder.next()
                ManualLayoutStore.saveSortOrder(activity, sortOrder)
                if (sortOrder != SortOrder.MANUAL) {
                    manualEditMode = false
                    selectedEditPackage = null
                    aimMoveActive = false
                    swapArmed = false
                }
                rebuildAppOrbs(force = true)
                playConfirmTone()
            },
            Triple("util_quick_settings", "Quick Set", "⚙") to {
                playConfirmTone()
                onOpenQuickSettings()
            },
            Triple("util_close_all", "Close All", "✕") to {
                playConfirmTone()
                val closed = onCloseAllApps()
                showCloseAllFeedback(closed)
                rebuildAppOrbs(force = true)
            },
        )

        specs.forEachIndexed { idx, (meta, action) ->
            val node = spawnOrbNode(
                root = root,
                id = meta.first,
                packageName = null,
                label = meta.second,
                badgeText = meta.third,
                slot = slots[idx],
                model = loaded.amber,
                accentColor = amber,
                isOpen = false,
                baseScale = 1.0f,
                onTrigger = action,
            )
            utilityNodes.add(node)
        }
    }

    private fun showCloseAllFeedback(closedCount: Int) {
        val node = utilityNodes.firstOrNull { it.id == "util_close_all" } ?: return
        closeAllFeedbackJob?.cancel()
        node.faceView.updateText("Closed $closedCount", "✓")
        closeAllFeedbackJob = scope.launch {
            delay(1800L)
            if (!disposed) {
                utilityNodes.firstOrNull { it.id == "util_close_all" }?.faceView?.updateText("Close All", "✕")
            }
        }
    }

    private fun updateUtilityLabels() {
        utilityNodes.forEach { node ->
            when (node.id) {
                "util_vr_mr" -> node.faceView.updateText(
                    if (vrModeEnabled) "VR" else "MR",
                    if (vrModeEnabled) "◉" else "◎",
                )
                "util_layer" -> node.faceView.updateText("Layer ${currentPage + 1}/$pageCount", "⇄")
                "util_sort" -> node.faceView.updateText(sortOrder.label, "⇅")
            }
        }
    }

    private fun toggleManualEditMode() {
        manualEditMode = !manualEditMode
        if (!manualEditMode) {
            selectedEditPackage = null
            aimMoveActive = false
            swapArmed = false
        }
        refreshSelectionVisuals()
        updateManualEditPanel()
        playConfirmTone()
    }

    private fun toggleAimMove() {
        if (!manualEditMode || selectedEditPackage == null) return
        swapArmed = false
        aimMoveActive = !aimMoveActive
        updateManualEditPanel()
        playConfirmTone()
    }

    private fun toggleSwapMode() {
        if (!manualEditMode || selectedEditPackage == null) return
        aimMoveActive = false
        swapArmed = !swapArmed
        updateManualEditPanel()
        playConfirmTone()
    }

    private fun handleResetManualAction() {
        val sel = selectedEditPackage
        if (sel != null) {
            val current = manualTransforms[sel] ?: return
            val resetT = ManualLayoutMath.defaultTransformForIndex(current.orderIndex)
            manualTransforms = manualTransforms.toMutableMap().apply { put(sel, resetT) }
            ManualLayoutStore.saveLayout(activity, manualTransforms)
            applyTransformLive(sel, resetT)
            aimMoveActive = false
            swapArmed = false
            updateManualEditPanel()
            playConfirmTone()
            return
        }
        // Double-tap Reset with nothing selected resets the entire custom layout.
        val now = SystemClock.uptimeMillis()
        if (now - lastResetTapMs < 1500L) {
            lastResetTapMs = 0L
            ManualLayoutStore.clearLayout(activity)
            manualTransforms = emptyMap()
            aimMoveActive = false
            swapArmed = false
            rebuildAppOrbs(force = true)
            playDoubleConfirmTone()
        } else {
            lastResetTapMs = now
            manualEditPanelView?.updateState(
                editMode = manualEditMode,
                statusText = "Tap Reset again to reset ALL orbs",
                hasSelection = false,
                aimMoveActive = false,
                swapActive = false,
            )
            playConfirmTone()
        }
    }

    fun nudgeSelectedOrbDistance(deltaM: Float): Boolean {
        if (!manualEditMode) return false
        val pkg = selectedEditPackage ?: return false
        val current = manualTransforms[pkg] ?: return false
        val next = ManualLayoutMath.nudgeRadius(current, deltaM)
        manualTransforms = manualTransforms.toMutableMap().apply { put(pkg, next) }
        ManualLayoutStore.saveLayout(activity, manualTransforms)
        applyTransformLive(pkg, next)
        updateManualEditPanel()
        return true
    }

    private fun nudgeSelectedOrbScale(factor: Float) {
        val pkg = selectedEditPackage ?: return
        val current = manualTransforms[pkg] ?: return
        val next = ManualLayoutMath.nudgeScale(current, factor)
        manualTransforms = manualTransforms.toMutableMap().apply { put(pkg, next) }
        ManualLayoutStore.saveLayout(activity, manualTransforms)
        applyTransformLive(pkg, next)
        updateManualEditPanel()
    }

    private fun nudgeSelectedOrbAngles(deltaAzDeg: Float, deltaElDeg: Float) {
        val pkg = selectedEditPackage ?: return
        val current = manualTransforms[pkg] ?: return
        val next = ManualLayoutMath.nudgeAngles(current, deltaAzDeg, deltaElDeg)
        manualTransforms = manualTransforms.toMutableMap().apply { put(pkg, next) }
        ManualLayoutStore.saveLayout(activity, manualTransforms)
        applyTransformLive(pkg, next)
        updateManualEditPanel()
    }

    private fun applyTransformLive(pkg: String, transform: ManualOrbTransform) {
        val node = appNodes.firstOrNull { it.packageName == pkg } ?: return
        val newPose = ConstellationLayout.sphericalPose(
            radius = transform.radiusM,
            azimuthDeg = transform.azimuthDeg,
            elevationDeg = transform.elevationDeg,
        )
        node.homePos = newPose.position
        node.homePose = newPose.toXrPose()
        node.outwardDir = newPose.position.normalized()
        node.baseScale = transform.scale
        node.detector = createPokeDetectorForScale(transform.scale)
        node.anchor.setPose(node.homePose, Space.PARENT)
        node.lastState = PokeState.IDLE
        node.lastDepth = -1f
        refreshNodeHoverVisual(node)
    }

    private fun refreshSelectionVisuals() {
        for (node in appNodes) {
            node.isSelectedForEdit = (manualEditMode && node.packageName == selectedEditPackage)
            refreshNodeHoverVisual(node)
        }
    }

    private fun handleOrbActivated(node: OrbNode) {
        val pkg = node.packageName
        if (pkg == null) {
            // Utility orbs always run normally.
            node.onTrigger()
            return
        }
        if (manualEditMode) {
            when {
                aimMoveActive && pkg == selectedEditPackage -> {
                    aimMoveActive = false
                    ManualLayoutStore.saveLayout(activity, manualTransforms)
                    playDoubleConfirmTone()
                }
                swapArmed && selectedEditPackage != null && selectedEditPackage != pkg -> {
                    val firstPkg = selectedEditPackage!!
                    manualTransforms = ManualLayoutMath.swapOrbs(manualTransforms, firstPkg, pkg)
                    ManualLayoutStore.saveLayout(activity, manualTransforms)
                    swapArmed = false
                    selectedEditPackage = null
                    rebuildAppOrbs(force = true)
                    playDoubleConfirmTone()
                    return
                }
                else -> {
                    selectedEditPackage = pkg
                    aimMoveActive = false
                    swapArmed = false
                    playConfirmTone()
                }
            }
            refreshSelectionVisuals()
            updateManualEditPanel()
            return
        }
        node.onTrigger()
    }

    private fun createPokeDetectorForScale(scale: Float): PokeLaunchDetector = PokeLaunchDetector(
        proximityRadiusM = 0.13f * scale,
        pokeRadiusM = 0.068f * scale,
        deepPokeRadiusM = 0.048f * scale,
    )

    private fun spawnOrbNode(
        root: Entity,
        id: String,
        packageName: String?,
        label: String,
        badgeText: String,
        slot: ConstellationSlot,
        model: GltfModel,
        accentColor: Int,
        isOpen: Boolean,
        baseScale: Float,
        onTrigger: () -> Unit,
    ): OrbNode {
        val homePose = slot.pose.toXrPose()
        val homePos = slot.pose.position
        val outwardDir = homePos.normalized()

        val anchor = Entity.create(
            session = session,
            name = "orb_$id",
            pose = homePose,
            parent = root,
        )
        anchor.setScale(baseScale, Space.PARENT)

        val orbEntity = GltfModelEntity.create(session, model, Pose.Identity, anchor)

        lateinit var nodeRef: OrbNode
        val faceView = BubbleFaceView(
            context = activity,
            label = label,
            badgeText = badgeText,
            accentColor = accentColor,
            isOpen = isOpen,
            onClick = { handleOrbActivated(nodeRef) },
            onLongClick = if (packageName != null) {
                {
                    if (!manualEditMode) {
                        playDoubleConfirmTone()
                        onOpenAppInfo(packageName)
                        true
                    } else {
                        false
                    }
                }
            } else {
                null
            },
        )

        // Seated inside the r=0.064m crystal sphere right at its center (+2mm forward)
        // so ray, panel click, GLB mesh, and bare-hand poke sphere all coincide.
        val facePanel = PanelEntity.create(
            session = session,
            view = faceView,
            dimensions = FloatSize2d(BUBBLE_FACE_SIZE_M, BUBBLE_FACE_SIZE_M),
            name = "face_$id",
            pose = Pose(Vector3(0f, 0f, BUBBLE_FACE_Z_OFFSET_M), Quaternion.Identity),
            parent = anchor,
        )
        runCatching { facePanel.cornerRadius = BUBBLE_FACE_SIZE_M * 0.5f }

        val node = OrbNode(
            id = id,
            packageName = packageName,
            label = label,
            homePos = homePos,
            homePose = homePose,
            outwardDir = outwardDir,
            anchor = anchor,
            orbEntity = orbEntity,
            facePanel = facePanel,
            faceView = faceView,
            detector = createPokeDetectorForScale(baseScale),
            accentColor = accentColor,
            baseScale = baseScale,
            onTrigger = onTrigger,
        )
        nodeRef = node

        val interactable = InteractableComponent.create(session, mainExecutor) { event ->
            handleRayInputEvent(node, event)
        }
        orbEntity.addComponent(interactable)

        return node
    }

    fun startPuckLaser() {
        if (disposed) return
        if (puckLaserController == null) {
            puckLaserController = PuckLaserController(activity) { dir, active ->
                if (!disposed) {
                    currentLaserDir = dir
                    laserActive = active
                    updateLaserBeamAndHitTest()
                }
            }
        }
        puckLaserController?.start()
    }

    fun stopPuckLaser() {
        puckLaserController?.stop()
        laserBeamEntity?.setEnabled(false)
        laserReticleEntity?.setEnabled(false)
        currentLaserHitNode?.let { prev ->
            prev.hoveredByLaser = false
            refreshNodeHoverVisual(prev)
        }
        currentLaserHitNode = null
    }

    fun recenterLaser() {
        puckLaserController?.recenter()
        playConfirmTone()
        Log.i(TAG, "Laser recentered forward")
    }

    fun triggerLaserClick(): Boolean {
        if (manualEditMode && aimMoveActive && selectedEditPackage != null) {
            aimMoveActive = false
            ManualLayoutStore.saveLayout(activity, manualTransforms)
            updateManualEditPanel()
            playDoubleConfirmTone()
            return true
        }
        val hitNode = currentLaserHitNode ?: return false
        Log.i(TAG, "Laser click triggered ${hitNode.id}")
        playConfirmTone()
        handleOrbActivated(hitNode)
        return true
    }

    fun triggerLaserLongPress(): Boolean {
        if (manualEditMode) return false
        val pkg = currentLaserHitNode?.packageName ?: return false
        Log.i(TAG, "Laser long-press App Info for $pkg")
        playDoubleConfirmTone()
        onOpenAppInfo(pkg)
        return true
    }

    fun cycleLayer(delta: Int) {
        if (pageCount <= 1) return
        currentPage = ((currentPage + delta) % pageCount + pageCount) % pageCount
        rebuildAppOrbs()
        playConfirmTone()
    }

    private fun updateLaserBeamAndHitTest() {
        val beam = laserBeamEntity ?: return
        val reticle = laserReticleEntity ?: return
        if (!laserActive || disposed) {
            beam.setEnabled(false)
            reticle.setEnabled(false)
            return
        }

        val origin = LASER_ORIGIN_IN_ROOT
        val dir = currentLaserDir.normalized()
        val beamRot = PuckLaserMath.orientationFromMinusZ(dir).toXrQuat()

        // While Aim-Move is active in Manual mode, glide the selected orb smoothly along the ray.
        val selPkg = selectedEditPackage
        if (manualEditMode && aimMoveActive && selPkg != null) {
            val currentT = manualTransforms[selPkg]
            if (currentT != null) {
                val moved = ManualLayoutMath.moveAlongRay(currentT, origin, dir)
                manualTransforms = manualTransforms.toMutableMap().apply { put(selPkg, moved) }
                applyTransformLive(selPkg, moved)
                val now = SystemClock.uptimeMillis()
                if (now - lastAimSaveMs > 250L) {
                    lastAimSaveMs = now
                    ManualLayoutStore.saveLayout(activity, manualTransforms)
                }
                val aimEnd = origin + dir * moved.radiusM
                beam.setEnabled(true)
                beam.setPose(Pose(origin.toXrVector3(), beamRot), Space.PARENT)
                beam.setScale(Vector3(1f, 1f, moved.radiusM.coerceIn(0.20f, 2.2f)), Space.PARENT)
                reticle.setEnabled(true)
                reticle.setPose(Pose(aimEnd.toXrVector3(), beamRot), Space.PARENT)
                reticle.setScale(1.2f, Space.PARENT)
                updateManualEditPanel()
                return
            }
        }

        val allNodes = ArrayList<OrbNode>(appNodes.size + utilityNodes.size)
        allNodes.addAll(appNodes)
        allNodes.addAll(utilityNodes)

        val targets = allNodes.map { LaserTarget(it.id, it.homePos, LASER_HIT_RADIUS_M * it.baseScale) }
        val hit = PuckLaserMath.findClosestOrbHit(origin, dir, targets)
        val beamLen = (hit?.distanceM ?: DEFAULT_LASER_LENGTH_M).coerceIn(0.15f, 2.2f)
        val endPoint = hit?.hitPoint ?: (origin + dir * beamLen)

        beam.setEnabled(true)
        beam.setPose(Pose(origin.toXrVector3(), beamRot), Space.PARENT)
        beam.setScale(Vector3(1f, 1f, beamLen), Space.PARENT)

        reticle.setEnabled(true)
        reticle.setPose(Pose(endPoint.toXrVector3(), beamRot), Space.PARENT)
        reticle.setScale(if (hit != null) 1.25f else 0.85f, Space.PARENT)

        val newHitNode = hit?.let { h -> allNodes.firstOrNull { it.id == h.targetId } }
        if (newHitNode !== currentLaserHitNode) {
            currentLaserHitNode?.let { prev ->
                prev.hoveredByLaser = false
                refreshNodeHoverVisual(prev)
            }
            currentLaserHitNode = newHitNode
            newHitNode?.let { next ->
                next.hoveredByLaser = true
                refreshNodeHoverVisual(next)
            }
        }
    }

    private fun refreshNodeHoverVisual(node: OrbNode) {
        val effectiveState = when {
            node.detector.state != PokeState.IDLE -> node.detector.state
            node.isSelectedForEdit -> PokeState.PROXIMITY
            node.hoveredByLaser || node.hoveredByRay -> PokeState.PROXIMITY
            else -> PokeState.IDLE
        }
        applyVisualState(node, effectiveState, node.lastDepth.coerceAtLeast(0f))
    }

    private fun cancelPinchHold(node: OrbNode) {
        node.pinchHoldJob?.cancel()
        node.pinchHoldJob = null
        node.faceView.updateText(node.label, node.label.take(1).uppercase())
    }

    private fun handleRayInputEvent(node: OrbNode, event: InputEvent) {
        when (event.action) {
            InputEvent.Action.HOVER_ENTER -> {
                node.hoveredByRay = true
                refreshNodeHoverVisual(node)
            }
            InputEvent.Action.HOVER_EXIT -> {
                node.hoveredByRay = false
                cancelPinchHold(node)
                refreshNodeHoverVisual(node)
            }
            InputEvent.Action.DOWN -> {
                val pkg = node.packageName
                node.pinchLongPressTriggered = false
                if (pkg != null && !manualEditMode) {
                    cancelPinchHold(node)
                    node.pinchHoldJob = scope.launch {
                        delay(PINCH_PREVIEW_MS)
                        if (disposed) return@launch
                        applyVisualState(node, PokeState.POKING, 0.7f)
                        node.faceView.updateText("App Info…", "ℹ")
                        delay(PINCH_LONG_PRESS_MS - PINCH_PREVIEW_MS)
                        if (disposed) return@launch
                        node.pinchLongPressTriggered = true
                        node.faceView.updateText(node.label, node.label.take(1).uppercase())
                        playDoubleConfirmTone()
                        Log.i(TAG, "Pinch long-press App Info for $pkg")
                        onOpenAppInfo(pkg)
                    }
                }
            }
            InputEvent.Action.UP -> {
                val wasLongPress = node.pinchLongPressTriggered
                node.pinchLongPressTriggered = false
                cancelPinchHold(node)
                refreshNodeHoverVisual(node)
                if (!wasLongPress) {
                    handleOrbActivated(node)
                }
            }
            InputEvent.Action.CANCEL -> {
                node.pinchLongPressTriggered = false
                cancelPinchHold(node)
                refreshNodeHoverVisual(node)
            }
            else -> {}
        }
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

    private fun observeHand(hand: Hand?, isLeft: Boolean) {
        if (hand == null) return
        val cursor = if (isLeft) leftFingerCursor else rightFingerCursor
        val job = scope.launch {
            activity.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                hand.state.collect { state ->
                    val root = rootEntity
                    if (disposed || root == null || state.trackingState != TrackingState.TRACKING) {
                        cursor?.setEnabled(false)
                        if (isLeft) leftTipInRoot = null else rightTipInRoot = null
                        evaluatePokeTargets()
                        return@collect
                    }

                    val tipPose = state.handJoints[HandJointType.INDEX_TIP]
                    if (tipPose == null) {
                        cursor?.setEnabled(false)
                        if (isLeft) leftTipInRoot = null else rightTipInRoot = null
                        evaluatePokeTargets()
                        return@collect
                    }

                    // CRITICAL FIX: transform INDEX_TIP from PerceptionSpace into rootEntity space!
                    val tipInRootXr = runCatching {
                        session.scene.perceptionSpace.transformPositionTo(tipPose.translation, root)
                    }.getOrNull()
                    if (tipInRootXr == null) {
                        cursor?.setEnabled(false)
                        if (isLeft) leftTipInRoot = null else rightTipInRoot = null
                        evaluatePokeTargets()
                        return@collect
                    }

                    cursor?.setEnabled(true)
                    cursor?.setPose(Pose(tipInRootXr, Quaternion.Identity), Space.PARENT)

                    val tipVec = tipInRootXr.toVec3()
                    if (isLeft) leftTipInRoot = tipVec else rightTipInRoot = tipVec
                    evaluatePokeTargets()
                }
            }
        }
        trackingJobs.add(job)
    }

    private fun evaluatePokeTargets() {
        val left = leftTipInRoot
        val right = rightTipInRoot
        val nowMs = SystemClock.uptimeMillis()

        val allNodes = ArrayList<OrbNode>(appNodes.size + utilityNodes.size)
        allNodes.addAll(appNodes)
        allNodes.addAll(utilityNodes)

        for (node in allNodes) {
            val minDist = when {
                left != null && right != null -> minOf(left.distanceTo(node.homePos), right.distanceTo(node.homePos))
                left != null -> left.distanceTo(node.homePos)
                right != null -> right.distanceTo(node.homePos)
                else -> Float.MAX_VALUE
            }

            val update = if (minDist < Float.MAX_VALUE) {
                node.detector.update(minDist, nowMs)
            } else {
                node.detector.reset()
            }

            val effectiveState = if (update.state == PokeState.IDLE && (node.hoveredByRay || node.hoveredByLaser || node.isSelectedForEdit)) {
                PokeState.PROXIMITY
            } else {
                update.state
            }
            applyVisualState(node, effectiveState, update.pressDepth01)

            if (update.shouldLaunch) {
                Log.i(TAG, "Poke launched ${node.id} (dist=${"%.3f".format(minDist)}m)")
                handleOrbActivated(node)
            }
        }
    }

    private fun applyVisualState(node: OrbNode, state: PokeState, pressDepth01: Float) {
        val depthChanged = kotlin.math.abs(node.lastDepth - pressDepth01) >= 0.04f
        if (node.lastState == state && !depthChanged) return
        node.lastState = state
        node.lastDepth = pressDepth01

        node.faceView.updateVisualState(state, selectedForEdit = node.isSelectedForEdit)

        val hoverMultiplier = when {
            state == PokeState.POKING -> 1.28f
            node.isSelectedForEdit -> 1.20f
            state == PokeState.PROXIMITY -> 1.15f
            else -> 1.0f
        }
        node.anchor.setScale(node.baseScale * hoverMultiplier, Space.PARENT)

        // Tactile radial push-back away from user when poking into the orb.
        val pushM = if (state == PokeState.POKING) pressDepth01 * POKE_PUSH_MAX_M else 0f
        if (pushM > 0.0005f) {
            val pushedPos = node.homePos + node.outwardDir * pushM
            node.anchor.setPose(Pose(pushedPos.toXrVector3(), node.homePose.rotation), Space.PARENT)
        } else {
            node.anchor.setPose(node.homePose, Space.PARENT)
        }
    }

    private fun playConfirmTone() {
        runCatching {
            toneGenerator?.startTone(ToneGenerator.TONE_PROP_BEEP, 45)
        }
    }

    private fun playDoubleConfirmTone() {
        runCatching {
            toneGenerator?.startTone(ToneGenerator.TONE_PROP_BEEP2, 95)
        }
    }

    private fun clearNodes(list: MutableList<OrbNode>) {
        for (node in list) {
            node.pinchHoldJob?.cancel()
            node.pinchHoldJob = null
            runCatching { node.facePanel.parent = null }
            runCatching { node.orbEntity.parent = null }
            runCatching { node.anchor.parent = null }
        }
        list.clear()
    }

    fun refresh() {
        rebuildAppOrbs(force = true)
    }

    fun dispose() {
        disposed = true
        closeAllFeedbackJob?.cancel()
        closeAllFeedbackJob = null
        stopPuckLaser()
        puckLaserController = null
        observeJob?.cancel()
        observeJob = null
        trackingJobs.forEach { it.cancel() }
        trackingJobs.clear()
        clearNodes(appNodes)
        clearNodes(utilityNodes)
        runCatching { manualEditPanel?.parent = null }
        manualEditPanel = null
        manualEditPanelView = null
        runCatching { laserBeamEntity?.parent = null }
        runCatching { laserReticleEntity?.parent = null }
        runCatching { leftFingerCursor?.parent = null }
        runCatching { rightFingerCursor?.parent = null }
        runCatching { cageEntity?.parent = null }
        runCatching { rootEntity?.parent = null }
        laserBeamEntity = null
        laserReticleEntity = null
        leftFingerCursor = null
        rightFingerCursor = null
        cageEntity = null
        rootEntity = null
        runCatching { toneGenerator?.release() }
        toneGenerator = null
    }

    private fun SpatialPose.toXrPose(): Pose = Pose(
        translation = Vector3(position.x, position.y, position.z),
        rotation = Quaternion(rotation.x, rotation.y, rotation.z, rotation.w),
    )

    private fun Quat.toXrQuat(): Quaternion = Quaternion(x, y, z, w)

    private fun Vector3.toVec3(): Vec3 = Vec3(x, y, z)
    private fun Vec3.toXrVector3(): Vector3 = Vector3(x, y, z)
}

/**
 * Lightweight native-View circular face seated inside each r=0.064m crystal orb.
 */
private class BubbleFaceView(
    context: Context,
    private val label: String,
    badgeText: String,
    private val accentColor: Int,
    private val isOpen: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Boolean)? = null,
) : LinearLayout(context) {

    private val bgDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Color.argb(0x70, 0x08, 0x12, 0x24))
        setStroke(dp(2), accentColor)
    }
    private val iconView: ImageView
    private val fallbackBadge: TextView
    private val labelView: TextView

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        background = bgDrawable
        val pad = dp(8)
        setPadding(pad, pad, pad, pad)
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
        if (onLongClick != null) {
            isLongClickable = true
            setOnLongClickListener { onLongClick() }
        }

        val iconSize = dp(60)
        iconView = ImageView(context).apply {
            layoutParams = LayoutParams(iconSize, iconSize)
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = GONE
        }
        fallbackBadge = TextView(context).apply {
            layoutParams = LayoutParams(iconSize, iconSize)
            gravity = Gravity.CENTER
            text = badgeText
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(0x55, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)))
            }
        }
        labelView = TextView(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4)
            }
            gravity = Gravity.CENTER
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        addView(iconView)
        addView(fallbackBadge)
        addView(labelView)
    }

    fun setIcon(drawable: Drawable) {
        iconView.setImageDrawable(drawable)
        iconView.visibility = VISIBLE
        fallbackBadge.visibility = GONE
    }

    fun updateText(newLabel: String, newBadge: String) {
        labelView.text = newLabel
        fallbackBadge.text = newBadge
    }

    fun updateVisualState(state: PokeState, selectedForEdit: Boolean = false) {
        when {
            selectedForEdit -> {
                bgDrawable.setColor(Color.argb(0xCC, 0x0A, 0x36, 0x52))
                bgDrawable.setStroke(dp(4), Color.parseColor("#FFFFD166"))
                labelView.setTextColor(Color.parseColor("#FFFFE599"))
            }
            state == PokeState.POKING -> {
                bgDrawable.setColor(Color.argb(0xCC, 0x0C, 0x42, 0x44))
                bgDrawable.setStroke(dp(4), Color.parseColor("#FF5CFFE0"))
                labelView.setTextColor(Color.parseColor("#FF5CFFE0"))
            }
            state == PokeState.PROXIMITY -> {
                bgDrawable.setColor(Color.argb(0xA0, 0x10, 0x26, 0x44))
                bgDrawable.setStroke(dp(3), Color.WHITE)
                labelView.setTextColor(Color.WHITE)
            }
            else -> {
                bgDrawable.setColor(
                    if (isOpen) Color.argb(0x88, 0x09, 0x26, 0x24) else Color.argb(0x70, 0x08, 0x12, 0x24),
                )
                bgDrawable.setStroke(dp(2), accentColor)
                labelView.setTextColor(Color.WHITE)
            }
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()
}
