/*
 * Copyright 2015-2016 Nickolay Savchenko
 * Copyright 2017-2021 Nikita Shakarun
 * Copyright 2019-2026 Yury Kharchenko
 * Modified for JL-Mod Plus.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package javax.microedition.shell;

import static android.content.pm.ActivityInfo.*;
import static io.github.h3nb.jlmodplus.util.Constants.*;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.ActivityManager;
import android.content.ComponentCallbacks2;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Point;
import android.util.Log;
import android.view.RoundedCorner;
import android.view.WindowInsets;
import android.media.AudioManager;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Messenger;
import android.util.TypedValue;
import android.view.KeyEvent;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import androidx.appcompat.widget.PopupMenu;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.lifecycle.Lifecycle;
import androidx.preference.PreferenceManager;

import java.io.File;
import java.io.IOException;
import android.app.AlertDialog;

import io.github.h3nb.jlmodplus.librarydb.LibraryAppRow;
import io.github.h3nb.jlmodplus.librarydb.LibraryDatabase;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import javax.microedition.lcdui.Canvas;
import javax.microedition.lcdui.Display;
import javax.microedition.lcdui.Displayable;
import javax.microedition.lcdui.Form;
import javax.microedition.lcdui.Screen;
import javax.microedition.lcdui.ViewHandler;
import javax.microedition.lcdui.event.SimpleEvent;
import javax.microedition.lcdui.keyboard.VirtualKeyboard;
import javax.microedition.lcdui.keyboard.VirtualKeyboardLayoutEditState;
import javax.microedition.lcdui.skin.SkinLayer;
import javax.microedition.midlet.PlatformRequestHandler;
import javax.microedition.shell.timing.EmulationSpeed;
import javax.microedition.shell.timing.TimingSession;
import javax.microedition.util.ContextHolder;

import io.github.h3nb.jlmodplus.BuildConfig;
import io.github.h3nb.jlmodplus.MainActivity;
import io.github.h3nb.jlmodplus.R;
import io.github.h3nb.jlmodplus.config.Config;
import io.github.h3nb.jlmodplus.config.ProfileModel;
import io.github.h3nb.jlmodplus.input.ControllerHostSink;
import io.github.h3nb.jlmodplus.input.ControllerInputRouter;
import io.github.h3nb.jlmodplus.input.HostCommand;
import io.github.h3nb.jlmodplus.mmapi.RuntimeAudioCoordinator;
import io.github.h3nb.jlmodplus.mmapi.camera.CameraRuntime;
import io.github.h3nb.jlmodplus.runtime.MidletKeepAliveService;
import io.github.h3nb.jlmodplus.runtime.RuntimeReplacementActivity;
import io.github.h3nb.jlmodplus.runtime.RuntimeSessionMarker;
import io.github.h3nb.jlmodplus.settings.RuntimeChromeClient;
import io.github.h3nb.jlmodplus.settings.RuntimeChromeState;
import io.github.h3nb.jlmodplus.util.EdgeToEdgeCompat;
import io.github.h3nb.jlmodplus.crashes.ManualLogCapture;
import io.github.h3nb.jlmodplus.ui.TransientNoticeComposeController;
import io.github.h3nb.jlmodplus.ui.AppBackgroundColors;
import io.github.h3nb.jlmodplus.ui.LegacyThemeColors;
import io.github.h3nb.jlmodplus.ui.LegacyUiColors;

public class MicroActivity extends AppCompatActivity {
	private static final int ORIENTATION_DEFAULT = 0;
	private static final int ORIENTATION_AUTO = 1;
	static final int ORIENTATION_PORTRAIT = 2;
	static final int ORIENTATION_LANDSCAPE = 3;
	private static final int DEFAULT_RUNTIME_TOOLBAR_HEIGHT_DP = 48;
	/** Window-switcher previews are stored at this width; taller cards crop. */
	private static final int PREVIEW_WIDTH = 240;
	private static final int MAX_IME_REQUEST_ATTEMPTS = 30;
	private static final long IME_REQUEST_RETRY_DELAY_MILLIS = 100L;
	private static final String STATE_EXPECTED_APP_ID = "expected_library_app_id";

	private final Object displayRequestLock = new Object();
	private volatile Displayable current;
	/** UI-thread owner of the Displayable actually mounted in displayableContainer. */
	private Displayable presentedDisplayable;
	private long displayRequestGeneration;
	private int displayRequestTabId = MidletTabRouter.NO_TAB;
	/** Process cleanup owned by this exact terminal Activity instance; UI-thread only. */
	@Nullable
	private Runnable pendingTerminalProcessCleanup;
	private boolean runtimeToolbarEnabled;
	private boolean showStatusBar;

	/** Trims runtime caches on a timer and when Android reports memory pressure. */
	private RuntimeMemoryJanitor memoryJanitor;
	private RuntimeChromeClient chromeClient;
	private boolean orientationLocked;
	private MicroLoader microLoader;
	private boolean pendingMidletLaunch;
	/** Main class of the suite running in this host; reused when opening extra tabs. */
	private String launchedMainClass;
	private String appName;
	private String[] pendingMidletClasses;
	private InputMethodManager inputMethodManager;
	private int menuKey;
	private boolean menuKeyLongPressHandled;
	private int imeToggleRequest;
	private String appPath;
	private long expectedAppId;
	private PresetAuthorityClient presetAuthorityClient;
	private RuntimeHostView binding;
	private RuntimeMenuComposeController runtimeMenuController;
	private MidletTabBarController tabBarController;
	private AmsRegistry amsRegistry;
	private VirtualKeyboard attachedVk;
	private final ActivityResultLauncher<String> cameraPermissionLauncher =
			registerForActivityResult(new ActivityResultContracts.RequestPermission(),
					granted -> CameraRuntime.onPermissionResult(this, granted));
	private final ActivityResultLauncher<String> notificationPermissionLauncher =
			registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
				// The keep-alive notification is posted only when the service is promoted to
				// foreground, so restart it once the permission exists.
				if (granted && MidletThread.hasLiveRuntime()) {
					MidletKeepAliveService.start(getApplicationContext());
				}
				showBatteryExemptionPrompt();
			});
	public interface AudioPermissionResult { void onResult(boolean granted); }
	private AudioPermissionResult pendingRecordingAudioPermission;
	private boolean recordingAudioGrantedWhilePaused;
	private final ActivityResultLauncher<String> recordingAudioPermissionLauncher =
			registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
				AudioPermissionResult waiter = pendingRecordingAudioPermission;
				if (waiter != null && granted &&
						!getLifecycle().getCurrentState().isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
					recordingAudioGrantedWhilePaused = true;
				} else {
					pendingRecordingAudioPermission = null;
					if (waiter != null) waiter.onResult(granted);
				}
			});
	public void requestRecordingAudioPermission(AudioPermissionResult callback) {
		if (pendingRecordingAudioPermission != null) {
			callback.onResult(false);
			return;
		}
		pendingRecordingAudioPermission = callback;
		recordingAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO);
	}

	private ControllerInputRouter controllerInputRouter;
	private long controllerTargetGeneration = 1L;
	private TransientNoticeComposeController runtimeNoticeController;
	private WindowInsetsCompat lastWindowInsets;
	/** True from an explicit external Android launch until this host resumes again. */
	private volatile boolean externalAndroidHandoff;
	private boolean skinLayerAvailable;
	private View overlayAnchor;
	private SharedPreferences defaultPreferences;
	private SharedPreferences runtimePreferences;
	private VirtualKeyboardEditTransaction virtualKeyboardEditTransaction;
	private EditorDonePlacement.Box layoutEditorPanelPlacement;
	private EditorDonePlacement.Box layoutEditorPanelBounds;
	private final Runnable virtualKeyboardEditorChromeUpdate =
			this::refreshVirtualKeyboardEditorChrome;
	private final SharedPreferences.OnSharedPreferenceChangeListener canvasThemeListener =
			(sharedPreferences, key) -> {
				if (binding != null && (PREF_THEME.equals(key) || PREF_ACCENT.equals(key))) {
					binding.getRoot().post(() -> {
						if (PREF_THEME.equals(key)) refreshRuntimeBackground();
						refreshRuntimeThemeColors();
					});
				}
			};
	private final View.OnLayoutChangeListener overlayAnchorLayoutListener =
			(view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) ->
					updateOverlayLocation();

	@Override
	public void onCreate(Bundle savedInstanceState) {
		lockNightMode();
		super.onCreate(savedInstanceState);
		EdgeToEdgeCompat.enableForComposeSurface(this);
		binding = new RuntimeHostView(this);
		setContentView(binding.getRoot());
		binding.layoutEditDone.setOnClickListener(ignored -> requestFinishVirtualKeyboardEdit());
		binding.layoutEditShowControls.setOnClickListener(ignored -> showControlsDialog());
		binding.layoutEditGridSize.setOnClickListener(ignored -> showEditorGridSizeMenu());
		binding.layoutEditGroupResize.setOnClickListener(ignored -> {
			VirtualKeyboard keyboard = ContextHolder.getVk();
			if (keyboard == null || !isVirtualKeyboardLayoutEditing()) return;
			boolean enabled = !keyboard.isEditorGroupResizeEnabled();
			keyboard.setEditorGroupResizeEnabled(enabled);
			binding.setLayoutEditGroupEnabled(enabled);
			toast(enabled ? R.string.layout_editor_group_on : R.string.layout_editor_group_off);
		});
		binding.layoutEditSnap.setOnClickListener(ignored -> showEditorSnapMenu());
		runtimeNoticeController = new TransientNoticeComposeController(binding.notices);
		ViewCompat.setOnApplyWindowInsetsListener(binding.getRoot(), (view, insets) -> {
			lastWindowInsets = insets;
			applyGuestInsets(current);
			return insets;
		});
		binding.displayableContainer.addOnLayoutChangeListener((view, left, top, right, bottom,
				oldLeft, oldTop, oldRight, oldBottom) -> updateOverlayLocation());
		binding.getRoot().addOnLayoutChangeListener((view, left, top, right, bottom,
				oldLeft, oldTop, oldRight, oldBottom) -> {
			if (left != oldLeft || top != oldTop || right != oldRight || bottom != oldBottom) {
				applyGuestInsets(current);
			}
		});
		binding.toolbar.addOnLayoutChangeListener((view, left, top, right, bottom,
				oldLeft, oldTop, oldRight, oldBottom) -> updateOverlayLocation());
		binding.overlay.addOnLayoutChangeListener((view, left, top, right, bottom,
				oldLeft, oldTop, oldRight, oldBottom) -> updateOverlayLocation());
		setVolumeControlStream(AudioManager.STREAM_MUSIC);
		SharedPreferences sp = PreferenceManager.getDefaultSharedPreferences(getApplicationContext());
		defaultPreferences = sp;
		runtimePreferences = RuntimeUiPreferences.get(this);
		sp.registerOnSharedPreferenceChangeListener(canvasThemeListener);
		runtimeToolbarEnabled = sp.getBoolean(PREF_TOOLBAR, false);
		showStatusBar = sp.getBoolean(PREF_STATUSBAR, false);

		chromeClient = new RuntimeChromeClient(this, new RuntimeChromeClient.Listener() {
			@Override
			public void onChromeChanged(@NonNull RuntimeChromeState state) {
				boolean toolbarEnabled = !state.getFullscreen();
				if (runtimeToolbarEnabled == toolbarEnabled && showStatusBar == state.getShowStatusBar()) return;
				runtimeToolbarEnabled = toolbarEnabled;
				showStatusBar = state.getShowStatusBar();
				refreshRuntimeChrome();
			}

			@Override
			public void onChromeError(@NonNull Exception failure) {
				Log.w("MicroActivity", "Could not update runtime chrome preferences", failure);
				toast(R.string.runtime_chrome_update_failed);
			}
		});
		chromeClient.start();
		if (sp.getBoolean(PREF_KEEP_SCREEN, false)) {
			getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
		}
		ContextHolder.setVibration(sp.getBoolean(PREF_VIBRATION, true));
		Canvas.setScreenshotRawMode(sp.getBoolean(PREF_SCREENSHOT_SWITCH, false));
		inputMethodManager = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
		// Install the Compose runtime host before intent validation so early error dialogs use the
		// same Material 3 surface as dialogs shown after a MIDlet has been loaded.
		initializeRuntimeMenu();
		Intent intent = getIntent();
		if (BuildConfig.FULL_EMULATOR) {
			appName = intent.getStringExtra(KEY_MIDLET_NAME);
			Uri data = intent.getData();
			if (data == null) {
				showErrorDialog(getString(R.string.runtime_invalid_intent));
				return;
			}
			appPath = data.toString();
		} else {
			appName = getTitle().toString();
			appPath = getApplicationInfo().dataDir + "/files/converted/midlet";
			File dir = new File(appPath);
			if (!dir.exists() && !dir.mkdirs()) {
				throw new RuntimeException("Can't access file system");
			}
		}
		updateRecentTaskDescription();
		expectedAppId = savedInstanceState == null
				? intent.getLongExtra(KEY_LIBRARY_APP_ID, 0L)
				: savedInstanceState.getLong(
						STATE_EXPECTED_APP_ID, intent.getLongExtra(KEY_LIBRARY_APP_ID, 0L));
		presetAuthorityClient = new PresetAuthorityClient(this);
		String requestedMainClass = intent.getStringExtra(KEY_MIDLET_CLASS);
		microLoader = MidletThread.findLiveRuntime(appPath, expectedAppId, requestedMainClass);
		boolean reattachingRuntime = microLoader != null;
		if (!reattachingRuntime && MidletThread.hasRuntimeHeap()) {
			// A different or retiring guest heap cannot host this request. Keep the original intent
			// in the main process, which waits for this exact process to die before launching it.
			requestRuntimeReplacement(new Intent(intent));
			return;
		}
		if (reattachingRuntime) {
			expectedAppId = microLoader.getExpectedAppId();
			if (expectedAppId > 0L) {
				intent.putExtra(KEY_LIBRARY_APP_ID, expectedAppId);
			}
			boolean explicitRuntimeSelection = savedInstanceState == null
					&& (intent.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0;
			if (explicitRuntimeSelection) {
				MidletThread.selectRuntimeForForeground();
			}
			if (!MidletThread.isRuntimeSelected()) {
				// Do not attach guest presentation during recreation/history. Navigation waits for
				// onStart(), so merely rebuilding a background task cannot foreground JL-Mod.
				return;
			}
		}
		MicroActivity previousHost = ContextHolder.getActivity();
		if (reattachingRuntime && previousHost != null && previousHost != this) {
			// Release the View actually mounted by the old host before publishing this replacement.
			// This also covers an MIDP Alert overlay, where Display.current is the Alert while the
			// underlying Canvas/Screen View is still mounted in the old Activity.
			previousHost.releaseMountedPresentationForReplacement();
		}
		ContextHolder.setCurrentActivity(this);
		CameraRuntime.attachHost(this,
				() -> cameraPermissionLauncher.launch(Manifest.permission.CAMERA),
				() -> updateRuntimeMenuState(current));
		if (!reattachingRuntime) {
			PresetAuthorityClient.PrepareResult prepared =
					presetAuthorityClient.prepareRuntime(appPath, expectedAppId);
			if (!prepared.isSuccess()) {
				if (!prepared.isStale()) Config.openSettings(this, appName, appPath, expectedAppId);
				finish();
				return;
			}
			expectedAppId = prepared.appId();
			intent.putExtra(KEY_LIBRARY_APP_ID, expectedAppId);
			String guestLocale = MidletLocaleResolver.resolve(this);
			// The first tab must own the router selection before the loader snapshots
			// its tab id; otherwise the guest mounts under tab 0 while the host
			// presents tab 1 and SetCurrentEvent drops every presentation request.
			ensurePrimaryTabSelection();
			if (tabBarController != null) tabBarController.refresh();
			microLoader = new MicroLoader(
					appPath, expectedAppId, prepared.builtInThemeLinked(), guestLocale);
			if (!microLoader.init()) {
				finish();
				return;
			}
			microLoader.applyConfiguration();
		}
		controllerInputRouter = new ControllerInputRouter(this, new ControllerHostSink() {
			@Override
			public Canvas currentCanvas() {
				return current instanceof Canvas ? (Canvas) current : null;
			}

			@Override
			public Displayable currentDisplayable() {
				return current;
			}

			@Override
			public io.github.h3nb.jlmodplus.input.ControllerHostTarget currentControllerTarget() {
				String displayableId = Integer.toHexString(System.identityHashCode(current));
				if (runtimeMenuController != null && runtimeMenuController.isMenuVisible()) {
					return new io.github.h3nb.jlmodplus.input.ControllerHostTarget(
							"runtime-host@" + displayableId, controllerTargetGeneration);
				}
				if (current instanceof Screen && ((Screen) current).isControllerModalActive()) {
					return new io.github.h3nb.jlmodplus.input.ControllerHostTarget(
							"screen-modal@" + displayableId, controllerTargetGeneration);
				}
				if (current instanceof Canvas && ((Canvas) current).isControllerKeypadVisible()) {
					return new io.github.h3nb.jlmodplus.input.ControllerHostTarget(
							"controller-keypad@" + displayableId, controllerTargetGeneration);
				}
				// Preserve the established plain Screen/Canvas routing policy. ControllerInputRouter
				// falls back to Displayable/Canvas identity for ownership without making an ordinary
				// MIDP Screen an explicit analog-host target.
				return null;
			}

			@Override
			public boolean onHostCommand(@NonNull HostCommand command, boolean pressed) {
				return handleHostCommand(command, pressed);
			}

			@Override
			public void onControllerInputAccepted() {
				Canvas canvas = currentCanvas();
				if (canvas != null) {
					canvas.controllerInputAccepted();
				}
			}

			@Override
			public void onControllerNotice(@NonNull String message) {
				toast(message);
			}

			@Override
			public boolean isControllerModalActive() {
				return (runtimeMenuController != null && runtimeMenuController.isMenuVisible())
						|| (current instanceof Screen && ((Screen) current).isControllerModalActive())
						|| (current instanceof Canvas && ((Canvas) current).isControllerKeypadVisible());
			}

		}, microLoader.getProfile());
		SkinLayer skinLayer = SkinLayer.getInstance();
		if (skinLayer != null) {
			skinLayerAvailable = true;
			binding.overlay.addLayer(skinLayer);
		}
		// SkinLayer is optional. Window cutout eligibility is a Canvas/window policy and
		// must be configured even when no decorative skin is active.
		configureDisplayCutoutWindow();
		VirtualKeyboard vk = ContextHolder.getVk();
		int orientation = microLoader.getOrientation();
		if (vk != null) {
			vk.setView(binding.overlay);
			vk.setLayoutEditObserver(this::scheduleVirtualKeyboardEditorChromeUpdate);
			binding.overlay.addLayer(vk);
			attachedVk = vk;
			if (vk.isPhone()) {
				orientation = ORIENTATION_PORTRAIT;
			}
		}
		setOrientation(orientation);
		menuKey = microLoader.getMenuKeyCode();
		ViewCompat.requestApplyInsets(binding.getRoot());
		binding.getRoot().post(this::updateOverlayLocation);

		getOnBackPressedDispatcher().addCallback(new OnBackPressedCallback(true) {
			@Override
			public void handleOnBackPressed() {
				// A visible host surface keeps first refusal. On the bare editing surface, short
				// Back requests the same transactional finish flow as the floating Done control.
				if (isRuntimeMenuVisible()) {
					closeOptionsMenu();
				} else if (isVirtualKeyboardLayoutEditing()) {
					requestFinishVirtualKeyboardEdit();
				} else {
					openOptionsMenu();
				}
			}
		});
		if (reattachingRuntime) {
			Display display = Display.getDisplay(null);
			if (display != null) {
				display.attachHost(this);
			}
		} else {
			// A guest can start audio in its constructor/startApp. Launch only after Android
			// has resumed this host so API 35+ focus eligibility is already established.
			pendingMidletLaunch = true;
		}
		publishRuntimeSession();
	}

	private void initializeRuntimeMenu() {
		runtimeMenuController = new RuntimeMenuComposeController(binding.toolbar,
				new RuntimeMenuActions() {
					@Override
					public void onExit() {
						showExitConfirmation();
					}

					@Override
					public void onRestart() {
						if (runtimeMenuController != null) runtimeMenuController.showRestartConfirmation();
					}

					@Override
					public void onSaveLog() {
						saveLog();
					}

					@Override
					public void onToggleOrientationLock() {
						toggleOrientationLock();
					}

					@Override
					public void onOpenImeKeyboard() {
						showImeKeyboardAfterMenuDismissal();
					}

					@Override
					public void onTakeScreenshot() {
						takeScreenshot();
					}

					@Override
					public void onLimitFps() {
						// The Compose controller owns the Material 3 input dialog.
					}

					@Override
					public void onSetFpsLimit(int value) {
						Canvas.setLimitFps(value);
					}

					@Override
					public void onResetFpsLimit() {
						Canvas.setLimitFps(-1);
					}

					@Override
					public void onToggleFullscreen() {
						if (chromeClient != null) chromeClient.setFullscreen(runtimeToolbarEnabled);
					}

					@Override
					public void onToggleRuntimeMenu() {
						toggleRuntimeMenuFromInput();
					}

					@Override
					public void onEmulationSpeed() {
						updateRuntimeMenuState(current);
					}

					@Override
					public void onSetEmulationSpeed(int value) {
						if (microLoader == null || !microLoader.setRuntimeEmulationSpeed(value)) {
							toast(R.string.error);
						} else {
							updateRuntimeMenuState(current);
						}
					}

					@Override
					public void onResetEmulationSpeed() {
						onSetEmulationSpeed(EmulationSpeed.NORMAL_PERCENT);
					}

					@Override
					public void onSwitchCamera() {
						if (CameraRuntime.isRecording()) {
							toast(R.string.runtime_camera_switch_recording);
							return;
						}
						CameraRuntime.switchCamera(message -> toast(R.string.runtime_camera_switch_failed));
					}

					@Override
					public void onOpenWindows() {
						if (tabBarController != null) tabBarController.openGrid();
					}

					@Override
					public void onTrimMemoryNow() {
						// An explicit clean also collects; the scheduled GC interval stays opt-in.
						applyMemoryJanitorSettings();
						memoryJanitor.trimNow();
						System.gc();
					}

					@Override
					public void onMemoryIntervalsChanged(int trimMinutes, int gcMinutes) {
						PreferenceManager.getDefaultSharedPreferences(getApplicationContext())
								.edit()
								.putInt(PREF_MEMORY_TRIM_MINUTES, trimMinutes)
								.putInt(PREF_PERIODIC_GC_MINUTES, gcMinutes)
								.apply();
						applyMemoryJanitorSettings();
					}

					@Override
					public void onEditVirtualKeyboardLayout() {
						if (runtimePreferences != null && runtimePreferences.getBoolean(
								RuntimeUiPreferences.HIDE_LAYOUT_EDIT_GUIDE, false)) {
							startVirtualKeyboardLayoutEdit();
						} else if (runtimeMenuController != null) {
							runtimeMenuController.showLayoutEditGuide();
						} else {
							startVirtualKeyboardLayoutEdit();
						}
					}


					@Override
					public void onFinishVirtualKeyboardLayout() {
						requestFinishVirtualKeyboardEdit();
					}

					@Override
					public void onSwitchVirtualKeyboardLayout() {
						if (ContextHolder.getVk() != null) {
							showSetLayoutDialog();
						}
					}

					@Override
					public void onShowControls() {
						if (ContextHolder.getVk() != null) {
							showControlsDialog();
						}
					}

					@Override
					public void onToggleVirtualKeyboardHidden() {
						VirtualKeyboard vk = ContextHolder.getVk();
						if (vk != null) {
							vk.setHiddenByUser(!vk.isHiddenByUser());
							updateRuntimeMenuState(current);
						}
					}
				},
				new RuntimeHostDialogActions() {
					@Override
					public void onMidletSelected(int index) {
						String[] classes = pendingMidletClasses;
						pendingMidletClasses = null;
						if (classes != null && index >= 0 && index < classes.length && microLoader != null) {
							getIntent().putExtra(KEY_MIDLET_CLASS, classes[index]);
							noteLaunchedSuite(classes[index]);
							microLoader.loadMidlet(classes[index], appName);
						}
					}

					@Override
					public void onMidletCancelled() {
						pendingMidletClasses = null;
						if (ContextHolder.getActivity() != MicroActivity.this
								|| !MidletThread.destroyApp(true)) {
							finishUnstartedRuntime(true);
						}
					}

					@Override
					public void onErrorAcknowledged() {
						if (ContextHolder.getActivity() != MicroActivity.this
								|| !MidletThread.destroyApp(true)) {
							finishUnstartedRuntime(true);
						}
					}

					@Override
					public void onRestartConfirmed() {
						restartMIDlet();
					}

					@Override
					public void onExitConfirmed(boolean openSettings) {
						hideSoftInput();
						if (openSettings) {
							Config.openSettings(MicroActivity.this, appName, appPath, expectedAppId);
						}
						if (ContextHolder.getActivity() != MicroActivity.this
								|| !MidletThread.destroyAllTabApps(!openSettings)) {
							finishUnstartedRuntime(!openSettings);
						}
					}

					@Override
					public void onShowControlsConfirmed(boolean[] hidden) {
						applyHiddenButtons(hidden);
					}

					@Override
					public void onSaveVirtualKeyboard(@Nullable String updateTarget) {
						VirtualKeyboardSaveResult result =
								applyVirtualKeyboardSave(updateTarget);
						if (!result.isLayoutCommitted()) {
							toast(R.string.virtual_controls_save_failed);
						} else {
							showVirtualKeyboardSaveWarnings(result, updateTarget);
						}
					}

					@Override
					public void onVirtualKeyboardEditSaved(@Nullable String updateTarget) {
						saveVirtualKeyboardEdit(updateTarget);
					}

					@Override
					public void onVirtualKeyboardEditDiscarded() {
						discardVirtualKeyboardEdit();
					}

					@Override
					public void onVirtualKeyboardEditContinued() {
						continueVirtualKeyboardEdit();
					}

					@Override
					public void onLayoutSelected(int index, @Nullable String updateTarget) {
						applyLayoutSelection(index, updateTarget);
					}

					@Override
					public void onLayoutEditGuideConfirmed(boolean dontShowAgain) {
						if (dontShowAgain && runtimePreferences != null) {
							runtimePreferences.edit()
									.putBoolean(RuntimeUiPreferences.HIDE_LAYOUT_EDIT_GUIDE, true)
									.apply();
						}
						startVirtualKeyboardLayoutEdit();
					}
				}, this::dispatchControllerKeyEventFromDialog,
				this::dispatchControllerGenericMotionEventFromDialog,
				this::beginControllerHostTargetChange);
		initializeMidletTabBar();
		setRuntimeToolbarHeight(getRuntimeToolbarHeight(getRuntimeChrome(current)));
		updateRuntimeMenuState(current);
	}

	private void initializeMidletTabBar() {
		ensurePrimaryTabSelection();
		tabBarController = new MidletTabBarController(binding.tabBar, amsRegistry,
				new MidletTabActions() {
					@Override
					public void onAddTab() {
						duplicateSelectedTab();
					}

					@Override
					public void onOpenSuitePicker() {
						showAddTabSuitePicker();
					}

					@Override
					public void onPickSuite(MidletTabSuite suite) {
						addTabAndLaunch(suite.getTitle(), suite.getAppPath(), suite.getExpectedAppId(), null);
					}

					@Override
					public void onSelectTab(int tabId) {
						switchToTab(tabId);
					}

					@Override
					public void onCloseTab(int tabId) {
						closeTab(tabId);
					}
				}, this::captureTabPreview, appName, this::refreshBackgroundTabPreviews);
	}

	private void refreshBackgroundTabPreviews(
			java.util.List<Integer> tabIds,
			BackgroundPreviewConsumer consumer) {
		for (int tabId : tabIds) {
			if (!MidletTabRouter.isTabRegistered(tabId)) {
				continue;
			}
			Display display = Display.forTab(tabId);
			if (display == null) {
				continue;
			}
			Displayable current = display.getCurrent();
			if (!(current instanceof Canvas canvas)) {
				continue;
			}
			display.postHostTask(() -> {
				if (!MidletTabRouter.isTabRegistered(tabId)
						|| display.getCurrent() != canvas
						|| canvas.isShown()) {
					return;
				}
				Bitmap preview = canvas.captureOffscreenPreview(PREVIEW_WIDTH);
				if (preview != null) {
					runOnUiThread(() -> consumer.onPreview(tabId, preview));
				}
			});
		}
	}

	/**
	 * Captures the mounted guest frame for the window switcher. Canvas content is
	 * a SurfaceView, so View.draw alone would only capture the host background.
	 */
	@Nullable
	private Bitmap captureTabPreview() {
		Displayable shown = presentedDisplayable;
		if (shown instanceof Canvas) {
			try {
				return scalePreview(((Canvas) shown).captureSoftwareScreenshot());
			} catch (RuntimeException failure) {
				Log.w("MicroActivity", "Could not capture tab preview", failure);
			}
		}
		View content = binding == null ? null : binding.displayableContainer;
		int width = content == null ? 0 : content.getWidth();
		int height = content == null ? 0 : content.getHeight();
		if (width <= 0 || height <= 0) {
			return null;
		}
		Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
		content.draw(new android.graphics.Canvas(bitmap));
		return scalePreview(bitmap);
	}

	private static Bitmap scalePreview(Bitmap source) {
		int width = source.getWidth();
		int height = source.getHeight();
		if (width <= PREVIEW_WIDTH || height <= 0) {
			return source;
		}
		int scaledHeight = Math.max(1, Math.round(height * PREVIEW_WIDTH / (float) width));
		Bitmap scaled = Bitmap.createScaledBitmap(source, PREVIEW_WIDTH, scaledHeight, true);
		source.recycle();
		return scaled;
	}

	/** Opens another tab running the game already shown in the selected tab. */
	private void duplicateSelectedTab() {
		int selected = amsRegistry.selectedId();
		for (AmsRegistry.Tab current : amsRegistry.snapshot()) {
			if (current.id == selected) {
				addTabAndLaunch(current.title != null ? current.title : appName,
						current.appPath, current.expectedAppId, current.mainClass);
				return;
			}
		}
	}

	private void addTabAndLaunch(String title, String path, long expectedAppId,
			@Nullable String mainClass) {
		int previous = amsRegistry.selectedId();
		AmsRegistry.Tab tab = amsRegistry.addTab(
				String.valueOf(amsRegistry.size() + 1), path, expectedAppId, mainClass, title);
		amsRegistry.selectTab(previous);
		tabBarController.refresh();
		publishRuntimeSession();
		launchTabMidlet(tab.id);
	}

	/** Loads the installed-games list for the new-tab picker. */
	private void showAddTabSuitePicker() {
		if (amsRegistry == null || appPath == null) {
			toast(R.string.error);
			return;
		}
		File converted = new File(appPath).getParentFile();
		File root = converted != null ? converted.getParentFile() : null;
		if (root == null) {
			toast(R.string.error);
			return;
		}
		new Thread(() -> {
			List<MidletTabSuite> picks = new ArrayList<>();
			LibraryDatabase db =
					LibraryDatabase.Companion.open(getApplicationContext(), root);
			try {
				for (LibraryAppRow row : db.libraryDao().getAppsNow()) {
					String path = new File(new File(root, "converted"),
							row.getStorageKey()).getPath();
					picks.add(new MidletTabSuite(row.getTitle(), path, row.getId()));
				}
			} finally {
				db.close();
			}
			runOnUiThread(() -> showAddTabSuiteDialog(picks));
		}).start();
	}

	private void showAddTabSuiteDialog(List<MidletTabSuite> picks) {
		if (isFinishing() || isDestroyed() || amsRegistry == null) {
			return;
		}
		if (picks.isEmpty()) {
			toast(R.string.error);
			return;
		}
		tabBarController.showSuitePicker(picks);
	}

	/** Ensures the primary tab exists and owns the router selection. */
	private int ensurePrimaryTabSelection() {
		if (amsRegistry == null) {
			amsRegistry = new AmsRegistry();
		}
		if (amsRegistry.size() == 0) {
			if (appPath == null) {
				// The Compose host installs the primary tab before the launch intent is
				// parsed, so wait until the suite identity and display name are known.
				return MidletTabRouter.NO_TAB;
			}
			amsRegistry.addTab("1", appPath, expectedAppId, null, appName);
		}
		int selected = MidletTabRouter.selectedTabId();
		if (selected == MidletTabRouter.NO_TAB || !amsRegistry.selectTab(selected)) {
			selected = amsRegistry.selectedId();
			amsRegistry.selectTab(selected);
		}
		MidletTabRouter.setSelectedTab(selected);
		return selected;
	}

	/**
	 * Publishes the live tab count and selected suite for the Library's running entry. Called
	 * only from tab mutations and Activity lifecycle callbacks, never from a frame loop.
	 */
	private void publishRuntimeSession() {
		if (amsRegistry == null) {
			return;
		}
		String lastAppPath = appPath;
		String lastAppName = appName;
		for (AmsRegistry.Tab tab : amsRegistry.snapshot()) {
			if (tab.id == amsRegistry.selectedId()) {
				if (tab.appPath != null) lastAppPath = tab.appPath;
				if (tab.title != null) lastAppName = tab.title;
				break;
			}
		}
		if (lastAppPath == null) {
			return;
		}
		RuntimeSessionMarker.write(this, amsRegistry.size(), lastAppPath, lastAppName);
	}

	@Nullable
	private String selectedTabTitle() {
		if (amsRegistry == null) {
			return null;
		}
		int selectedId = amsRegistry.selectedId();
		for (AmsRegistry.Tab tab : amsRegistry.snapshot()) {
			if (tab.id == selectedId && tab.title != null && !tab.title.isEmpty()) {
				return tab.title;
			}
		}
		return null;
	}

	/** Records the launched MIDlet on the selected tab for per-tab suite identity. */
	private void noteLaunchedSuite(String mainClass) {
		launchedMainClass = mainClass;
		if (amsRegistry != null) {
			amsRegistry.setTabSuite(MidletTabRouter.selectedTabId(), appPath, expectedAppId,
					mainClass);
		}
	}

	/**
	 * Re-attaches the current virtual keyboard after a tab launch replaces it.
	 * applyConfiguration() swaps the shared instance, which otherwise keeps a
	 * null view and crashes on the next touch.
	 */
	private void attachCurrentVirtualKeyboard() {
		if (binding == null || binding.overlay == null) {
			return;
		}
		VirtualKeyboard vk = ContextHolder.getVk();
		if (vk == attachedVk) {
			return;
		}
		if (attachedVk != null) {
			binding.overlay.removeLayer(attachedVk);
		}
		attachedVk = vk;
		if (vk != null) {
			vk.setView(binding.overlay);
			vk.setLayoutEditObserver(this::scheduleVirtualKeyboardEditorChromeUpdate);
			binding.overlay.addLayer(vk);
		}
	}

	/** Launches the suite recorded on a tab (falls back to the current host suite). */
	private void launchTabMidlet(int tabId) {
		AmsRegistry.Tab target = null;
		if (amsRegistry != null) {
			for (AmsRegistry.Tab candidate : amsRegistry.snapshot()) {
				if (candidate.id == tabId) {
					target = candidate;
					break;
				}
			}
		}
		String targetAppPath = target != null && target.appPath != null
				? target.appPath : appPath;
		long targetAppId = target != null && target.appPath != null ? target.expectedAppId
				: microLoader != null ? microLoader.getExpectedAppId() : expectedAppId;
		String targetMainClass = target != null
				? target.mainClass : launchedMainClass;
		String targetTitle = target != null && target.title != null
				? target.title : appName;
		if (microLoader == null) {
			toast(R.string.error);
			amsRegistry.closeTab(tabId);
			tabBarController.refresh();
			publishRuntimeSession();
			return;
		}
		MicroLoader tabLoader = new MicroLoader(
				targetAppPath, targetAppId,
				microLoader.isBuiltInThemeLinked(), microLoader.getGuestLocale(), tabId);
		if (!tabLoader.init()) {
			toast(R.string.error);
			amsRegistry.closeTab(tabId);
			tabBarController.refresh();
			switchToTab(MidletTabRouter.selectedTabId());
			return;
		}
		if (targetMainClass == null) {
			// The suite was picked from the library: resolve its MIDlets from
			// the manifest and let the user choose when there is more than one.
			launchTabChooser(tabId, tabLoader, targetAppPath, targetAppId,
					targetTitle);
			return;
		}
		if (amsRegistry != null) {
			amsRegistry.setTabSuite(tabId, targetAppPath, targetAppId, targetMainClass,
					targetTitle);
		}
		tabLoader.applyConfiguration();
		attachCurrentVirtualKeyboard();
		tabLoader.loadMidlet(targetMainClass, targetTitle);
		// Frame two moves the selection after the new tab has been measured.
		binding.tabBar.post(() -> switchToTab(tabId));
	}

	/** Resolves a picked suite's MIDlets and launches the chosen one on its tab. */
	private void launchTabChooser(int tabId, MicroLoader tabLoader, String targetAppPath,
			long targetAppId, String targetTitle) {
		Map<String, String> midlets;
		try {
			midlets = tabLoader.loadMIDletList();
		} catch (IOException failure) {
			toast(R.string.error);
			amsRegistry.closeTab(tabId);
			tabBarController.refresh();
			switchToTab(MidletTabRouter.selectedTabId());
			return;
		}
		if (midlets == null || midlets.isEmpty()) {
			toast(R.string.error);
			amsRegistry.closeTab(tabId);
			tabBarController.refresh();
			switchToTab(MidletTabRouter.selectedTabId());
			return;
		}
		if (midlets.size() == 1) {
			Map.Entry<String, String> only = midlets.entrySet().iterator().next();
			if (amsRegistry != null) {
				amsRegistry.setTabSuite(tabId, targetAppPath, targetAppId, only.getKey(),
						targetTitle);
			}
			tabLoader.applyConfiguration();
			attachCurrentVirtualKeyboard();
			tabLoader.loadMidlet(only.getKey(), targetTitle);
			binding.tabBar.post(() -> switchToTab(tabId));
			return;
		}
		List<String> classes = new ArrayList<>(midlets.keySet());
		String[] names = midlets.values().toArray(new String[0]);
		new AlertDialog.Builder(this)
				.setTitle(targetTitle)
				.setItems(names, (dialog, which) -> {
					String picked = classes.get(which);
					if (amsRegistry != null) {
						amsRegistry.setTabSuite(tabId, targetAppPath, targetAppId, picked,
								targetTitle);
					}
					tabLoader.applyConfiguration();
					attachCurrentVirtualKeyboard();
					tabLoader.loadMidlet(picked, targetTitle);
					binding.tabBar.post(() -> switchToTab(tabId));
				})
				.setOnCancelListener(dialog -> {
					// The tab never launched: drop the orphan without touching
					// the running tabs (destroyTabApp is null-thread safe).
					amsRegistry.closeTab(tabId);
					tabBarController.refresh();
					switchToTab(MidletTabRouter.selectedTabId());
				})
				.show();
	}

	/** Presents a tab: pause the outgoing guest, foreground the incoming one. */
	private void switchToTab(int tabId) {
		int previous = MidletTabRouter.selectedTabId();
		amsRegistry.selectTab(tabId);
		MidletTabRouter.setSelectedTab(tabId);
		if (previous != tabId) {
			MidletThread outgoing = MidletThread.forTab(previous);
			if (outgoing != null) {
				outgoing.sendBackground();
			}
		}
		synchronized (displayRequestLock) {
			// Per-tab presentation generations are independent; a stale host
			// generation must not reject the incoming tab's first request.
			displayRequestGeneration = 0L;
			displayRequestTabId = tabId;
		}
		MidletThread thread = MidletThread.forTab(tabId);
		if (thread != null) {
			thread.requestTabForeground();
		}
		// Only the selected tab is audible; background tabs keep running muted.
		RuntimeAudioCoordinator.onTabSelected(tabId);
		Display display = Display.forTab(tabId);
		if (display != null) {
			display.refreshHostPresentation();
		}
		Displayable incoming = display != null ? display.getCurrent() : null;
		tabBarController.refresh();
		publishRuntimeSession();
		updateRuntimeMenuState(incoming != null ? incoming : current);
	}

	/** Terminates one tab; the last tab keeps the legacy single-runtime departure. */
	private void closeTab(int tabId) {
		boolean lastTab = amsRegistry.size() <= 1;
		MidletThread.destroyTabApp(tabId);
		if (lastTab) {
			// destroyTabApp already started the terminal departure when no tabs remain.
			return;
		}
		amsRegistry.closeTab(tabId);
		switchToTab(amsRegistry.selectedId());
	}

	/**
	 * Called from the MIDlet thread when a tab's runtime terminates itself
	 * (quit, fatal error). Never kills the process while sibling tabs live.
	 */
	void onMidletTabTerminated(int tabId, boolean returnToLibrary) {
		runOnUiThread(() -> {
			amsRegistry.closeTab(tabId);
			if (amsRegistry.size() == 0) {
				RuntimeSessionMarker.clear(this);
				leaveRuntimeHost(returnToLibrary, null);
				return;
			}
			publishRuntimeSession();
			switchToTab(amsRegistry.selectedId());
		});
	}

	@Override
	protected void onSaveInstanceState(@NonNull Bundle outState) {
		if (expectedAppId > 0L) outState.putLong(STATE_EXPECTED_APP_ID, expectedAppId);
		super.onSaveInstanceState(outState);
	}

	private void updateRuntimeMenuState(@Nullable Displayable displayable) {
		if (runtimeMenuController == null) {
			return;
		}
		runtimeMenuController.updateCameraState(
				CameraRuntime.canSwitchCamera(),
				CameraRuntime.isFrontCamera(),
				CameraRuntime.isSwitchingCamera());
		GuestWindowPolicy.Chrome chrome = getRuntimeChrome(displayable);
		VirtualKeyboard vk = ContextHolder.getVk();
		TimingSession timingSession = microLoader == null ? null : microLoader.getTimingSession();
		boolean emulationSpeedAvailable = microLoader != null
				&& microLoader.isTimingTransformCompatible()
				&& timingSession != null
				&& !timingSession.isClosed();
		int emulationSpeedPercent = emulationSpeedAvailable
				? timingSession.speedPercentOr(EmulationSpeed.NORMAL_PERCENT)
				: EmulationSpeed.NORMAL_PERCENT;
		String title = displayable != null ? displayable.getTitle() : null;
		if (title != null && title.isEmpty()) {
			title = null;
		}
		// RuntimeMenuComposeController exposes a non-null Kotlin String. An incomplete internal
		// launch intent may omit KEY_MIDLET_NAME, so keep that malformed-input path on a safe
		// fallback instead of allowing a Java null to trip Kotlin's generated parameter check.
		String activeTabTitle = selectedTabTitle();
		String fallbackTitle = activeTabTitle != null
				? activeTabTitle
				: (appName == null ? getString(R.string.app_name) : appName);
		runtimeMenuController.update(
				title == null ? fallbackTitle : title,
				chrome.canvas,
				chrome.toolbarVisible,
				chrome.statusBarVisible,
				chrome.navigationBarVisible,
				inputMethodManager != null,
				vk != null,
				vk != null && vk.getLayoutEditMode() != VirtualKeyboard.LAYOUT_EOF,
				vk != null && vk.isHiddenByUser(),
				orientationLocked,
				emulationSpeedAvailable,
				emulationSpeedPercent);
		if (binding != null && binding.tabBar != null) {
			binding.tabBar.setVisibility(
					chrome.toolbarVisible ? View.VISIBLE : View.GONE);
		}
		if (tabBarController != null) {
			tabBarController.refresh();
		}
	}

	private GuestWindowPolicy.Chrome getRuntimeChrome(@Nullable Displayable displayable) {
		// A failed load can leave a loader without a profile while its host error dialog is open.
		ProfileModel profile = microLoader == null ? null : microLoader.getProfile();
		return GuestWindowPolicy.resolve(displayable instanceof Canvas, !runtimeToolbarEnabled,
				showStatusBar, profile != null && profile.allowDisplayCutout);
	}

	private int getRuntimeToolbarHeight(GuestWindowPolicy.Chrome chrome) {
		if (!chrome.toolbarVisible) {
			return 0;
		}
		int defaultToolbarHeight = Math.round(DEFAULT_RUNTIME_TOOLBAR_HEIGHT_DP
				* getResources().getDisplayMetrics().density);
		int standardHeight = Math.max(Math.round(getToolBarHeight()), defaultToolbarHeight);
		if (!chrome.canvas) return standardHeight;
		int width = binding.getRoot().getWidth();
		int height = binding.getRoot().getHeight();
		Configuration configuration = getResources().getConfiguration();
		if (width == 0 || height == 0) {
			width = configuration.screenWidthDp;
			height = configuration.screenHeightDp;
		}
		return Math.round(GuestWindowPolicy.canvasToolbarHeightDp(width, height,
				configuration.fontScale) * getResources().getDisplayMetrics().density);
	}

	private void setRuntimeToolbarHeight(int height) {
		LinearLayout.LayoutParams layoutParams =
				(LinearLayout.LayoutParams) binding.toolbar.getLayoutParams();
		if (layoutParams.height != Math.max(height, 0)) {
			layoutParams.height = Math.max(height, 0);
			binding.toolbar.setLayoutParams(layoutParams);
		}
	}

	public void lockNightMode() {
		int current = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
		if (current == Configuration.UI_MODE_NIGHT_YES) {
			AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES);
		} else {
			AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO);
		}
	}

	@Override
	protected void onStart() {
		super.onStart();
		if (MidletThread.hasLiveRuntime() && !MidletThread.isRuntimeSelected()) {
			// Android is now actually presenting this stale/restored host. Reconcile the emulator
			// destination without ever attaching or activating the deselected MIDlet.
			if (MidletThread.isLibraryReturnAllowed()) {
				startActivity(new Intent(this, MainActivity.class));
			}
			finish();
			return;
		}
		externalAndroidHandoff = false;
		beginAmsForegroundTransition();
	}

	@Override
	protected void onStop() {
		if (ContextHolder.getActivity() == this) {
			io.github.h3nb.jlmodplus.mmapi.RuntimeAudioCoordinator.onHostForegroundChanged(false);
			if (isChangingConfigurations()) {
				// Physical presentation disappears, but the MIDlet remains logically foreground.
				Display display = Display.getDisplay(null);
				if (display != null) {
					display.setHostVisible(false);
				}
			} else {
				beginAmsBackgroundTransition();
			}
		}
		super.onStop();
	}

	/**
	 * Commit LCDUI foreground after earlier callbacks, independently of MIDlet.startApp().
	 * MIDlet lifecycle callbacks remain serialized by MidletMain.
	 */
	void beginAmsForegroundTransition() {
		if (ContextHolder.getActivity() != this) {
			return;
		}
		long foregroundGeneration = Display.requestForeground();
		Display display = Display.getDisplay(null);
		if (display != null) {
			display.setHostVisible(true);
		}
		Display.postAfterPendingCallbacks(() -> {
			// onStart() can enqueue this barrier before LifecycleRegistry publishes STARTED.
			// The committed generation and current-host checks already fence out stale grants.
			if (ContextHolder.getActivity() != this
					|| (MidletThread.hasRuntimeHeap() && !MidletThread.isRuntimeSelected())
					|| !Display.grantForeground(foregroundGeneration)) {
				return;
			}
			MidletThread.amsForeground(foregroundGeneration);
		});
	}

	/**
	 * Revoke display ownership first so HIDE_NOTIFY enters MIDletEventQueue before the barrier that
	 * signals AMS background. Nothing waits across threads: the barrier merely posts to MidletMain.
	 */
	void beginAmsBackgroundTransition() {
		if (ContextHolder.getActivity() != this) {
			return;
		}
		Display.revokeForeground();
		Display display = Display.getDisplay(null);
		if (display != null) {
			display.setHostVisible(false);
		}
		Display.postAfterPendingCallbacks(MidletThread::amsBackground);
	}

	@Override
	protected void onResume() {
		super.onResume();
		CameraRuntime.onHostResumed(this);
		if (recordingAudioGrantedWhilePaused) {
			recordingAudioGrantedWhilePaused = false;
			AudioPermissionResult waiting = pendingRecordingAudioPermission;
			pendingRecordingAudioPermission = null;
			if (waiting != null) waiting.onResult(true);
		}
		io.github.h3nb.jlmodplus.mmapi.RuntimeAudioCoordinator.onHostForegroundChanged(true);
		if (pendingMidletLaunch) {
			pendingMidletLaunch = false;
			loadMIDlet();
		}
		externalAndroidHandoff = false;
		refreshRuntimeBackground();
		refreshRuntimeThemeColors();
		// Returning to the runtime must apply the current cutout policy even when
		// fullscreen did not change and no system-bar callback is dispatched.
		refreshRuntimeChrome();
		applyMemoryJanitorSettings();
		maybeAskBackgroundSetup();
		publishRuntimeSession();
	}

	/**
	 * Starts the memory janitor and applies the intervals stored in preferences. Settings
	 * runs in another process, so the values are re-read here rather than observed.
	 */
	private void applyMemoryJanitorSettings() {
		if (memoryJanitor == null) {
			memoryJanitor = new RuntimeMemoryJanitor(() -> runOnUiThread(() -> {
				if (tabBarController != null) tabBarController.clearPreviews();
			}));
		}
		// shortcut: interval changes apply on the next resume, not immediately.
		SharedPreferences sp = PreferenceManager.getDefaultSharedPreferences(getApplicationContext());
		memoryJanitor.setIntervals(
				sp.getInt(PREF_MEMORY_TRIM_MINUTES, 30),
				sp.getInt(PREF_PERIODIC_GC_MINUTES, 0));
	}

	@Override
	public void onTrimMemory(int level) {
		super.onTrimMemory(level);
		if (memoryJanitor == null) return;
		if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
				|| level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
				|| level == ComponentCallbacks2.TRIM_MEMORY_COMPLETE) {
			memoryJanitor.trimNow();
		}
	}
	private static boolean backgroundSetupAsked;

	/**
	 * Once per process, while a game runs: request notification permission (the keep-alive
	 * notification is hidden without it), then offer battery optimization exemption.
	 */
	private void maybeAskBackgroundSetup() {
		if (backgroundSetupAsked || !BuildConfig.FULL_EMULATOR || !MidletThread.hasLiveRuntime()) {
			return;
		}
		backgroundSetupAsked = true;
		if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU
				&& checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
				!= android.content.pm.PackageManager.PERMISSION_GRANTED) {
			notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS);
			return;
		}
		showBatteryExemptionPrompt();
	}

	private void showBatteryExemptionPrompt() {
		if (isFinishing() || isDestroyed() || MidletKeepAliveService.isBatteryOptimizationIgnored(this)) {
			return;
		}
		new AlertDialog.Builder(this)
				.setTitle(R.string.runtime_background_battery_title)
				.setMessage(R.string.runtime_background_battery_message)
				.setPositiveButton(R.string.runtime_background_battery_allow, (dialog, which) ->
						startActivity(MidletKeepAliveService.batteryOptimizationIntent(this)))
				.setNegativeButton(R.string.runtime_background_battery_later, null)
				.show();
	}

	@Override
	public void onPause() {
		if (pendingRecordingAudioPermission == null) {
			io.github.h3nb.jlmodplus.mmapi.capture.AudioCapturePlayer.pauseForHost();
		}
		CameraRuntime.onHostPaused(this);
		if (ContextHolder.getActivity() == this) {
			io.github.h3nb.jlmodplus.mmapi.RuntimeAudioCoordinator.onHostForegroundChanged(false);
		}
		if (controllerInputRouter != null) {
			controllerInputRouter.clear();
		}
		hideSoftInput();
		super.onPause();
	}

	@Override
	public void onConfigurationChanged(@NonNull Configuration newConfig) {
		super.onConfigurationChanged(newConfig);
		CameraRuntime.onHostConfigurationChanged(this);
		refreshRuntimeBackground();
		refreshRuntimeThemeColors();
		if (binding != null) {
			ViewCompat.requestApplyInsets(binding.getRoot());
			binding.getRoot().post(() -> applyGuestInsets(current));
		}
		scheduleVirtualKeyboardEditorChromeUpdate();
	}

	@Override
	protected void onDestroy() {
		// A resident runtime that merely yielded its host must keep the Library's running entry.
		// The registry always retains one tab, so the live runtime count is the real "not finished".
		if (isFinishing() && MidletThread.liveTabCount() == 0) {
			RuntimeSessionMarker.clear(this);
		} else {
			publishRuntimeSession();
		}
		Runnable processCleanup = pendingTerminalProcessCleanup;
		pendingTerminalProcessCleanup = null;
		if (memoryJanitor != null) {
			memoryJanitor.stop();
		}
		try {
			PlatformRequestHandler.cancelForHost(this);
			CameraRuntime.onHostDestroyed(this);
			AudioPermissionResult audioPermission = pendingRecordingAudioPermission;
			pendingRecordingAudioPermission = null;
			if (audioPermission != null) audioPermission.onResult(false);
			boolean currentHost = ContextHolder.getActivity() == this;
			if (currentHost) {
				MidletPermissionManager.cancelPending();
				Display display = Display.getDisplay(null);
				if (display != null) {
					display.detachHost();
				}
				clearMountedDisplayable();
				current = null;
				ContextHolder.clearCurrentActivity(this);
			}
			if (binding != null) binding.getRoot().removeCallbacks(virtualKeyboardEditorChromeUpdate);
			VirtualKeyboard vk = ContextHolder.getVk();
			if (currentHost && vk != null) vk.setLayoutEditObserver(null);
			if (controllerInputRouter != null) {
				controllerInputRouter.close();
				controllerInputRouter = null;
			}
			if (defaultPreferences != null) {
				defaultPreferences.unregisterOnSharedPreferenceChangeListener(canvasThemeListener);
				defaultPreferences = null;
			}
			if (chromeClient != null) {
				chromeClient.close();
				chromeClient = null;
			}
			runtimePreferences = null;
			// A MIDlet chooser, malformed archive, or Activity teardown can happen before a
			// MidletThread is started. In that window MicroLoader still owns any launch session.
			if (microLoader != null) {
				microLoader.closeTimingSessionIfNotTransferred();
			}
			super.onDestroy();
		} finally {
			// Do not kill the isolated process from inside Activity.onDestroy(). Posting to the same
			// main Looper guarantees this callback returns to Android before residual process cleanup
			// runs, without a delay or any cross-thread wait.
			if (processCleanup != null) {
				new Handler(Looper.getMainLooper()).post(processCleanup);
			}
		}
	}

	private void finishUnstartedRuntime(boolean returnToLibrary) {
		try {
			if (microLoader != null) {
				microLoader.closeTimingSessionIfNotTransferred();
			}
		} catch (Throwable ignored) {
			// Host cleanup must still finish even if launch-local resources cannot be released.
		}
		leaveRuntimeHost(returnToLibrary, null);
	}

	/**
	 * Leaves the current runtime host without defining MIDlet lifetime. A null cleanup keeps the
	 * live runtime resident; terminal callers attach process cleanup to the same idempotent departure.
	 */
	void leaveRuntimeHost(boolean returnToLibrary, @Nullable Runnable processCleanup) {
		runOnUiThread(() -> {
			MicroActivity currentHost = ContextHolder.getActivity();
			if (currentHost != null && currentHost != this) {
				// Configuration/host replacement may win between runtime policy and this UI runnable.
				// Transfer both navigation and any terminal cleanup to the attached host instance.
				currentHost.leaveRuntimeHost(returnToLibrary, processCleanup);
				return;
			}
			if (processCleanup != null && pendingTerminalProcessCleanup == null) {
				pendingTerminalProcessCleanup = processCleanup;
			}
			if (processCleanup != null) {
				// Terminal departure: hide the Library's running entry before it can be resumed.
				RuntimeSessionMarker.clear(this);
			}
			if (isDestroyed()) {
				runPendingTerminalProcessCleanup();
				return;
			}

			boolean departureStarted = isFinishing();
			boolean wasVisible = currentHost == this && isVisible();
			if (!departureStarted && wasVisible && returnToLibrary && !externalAndroidHandoff) {
				// MainActivity is singleTask. Start it once for one runtime-host departure, but never
				// replace an explicit browser/other-app destination that Android is still presenting.
				startActivity(new Intent(this, MainActivity.class));
			}
			if (!departureStarted) {
				finish();
			}
		});
	}

	private void runPendingTerminalProcessCleanup() {
		Runnable processCleanup = pendingTerminalProcessCleanup;
		pendingTerminalProcessCleanup = null;
		if (processCleanup != null) {
			processCleanup.run();
		}
	}

	private void clearMountedDisplayable() {
		Displayable mounted = presentedDisplayable;
		if (mounted != null) {
			mounted.clearDisplayableView();
		}
		presentedDisplayable = null;
	}

	private void releaseMountedPresentationForReplacement() {
		clearMountedDisplayable();
		if (binding != null) {
			binding.displayableContainer.removeAllViews();
		}
	}

	private void refreshRuntimeThemeColors() {
		if (binding == null) return;
		VirtualKeyboard keyboard = ContextHolder.getVk();
		boolean snapEnabled = keyboard == null || keyboard.isEditorSnapGridEnabled()
				|| keyboard.isEditorSnapControlsEnabled();
		boolean groupEnabled = keyboard == null || keyboard.isEditorGroupResizeEnabled();
		LegacyUiColors colors = LegacyThemeColors.snapshot(this);
		binding.refreshTheme(colors, snapEnabled, groupEnabled);
		if (keyboard != null) keyboard.updateHostColors(colors);
		if (current instanceof Canvas canvas) canvas.updateHostColors(colors);
	}

	private void refreshRuntimeBackground() {
		int background = AppBackgroundColors.argb(ProfileModel.isDarkTheme(this));
		if (current instanceof Canvas canvas) {
			canvas.updateBackgroundTheme(background);
			background = canvas.getHostBackgroundArgb();
			canvas.setHostBackgroundObserver(color -> {
				if (current == canvas && binding != null) {
					binding.displayableContainer.setBackgroundColor(color);
				}
			});
		}
		// The renderer is inside this padded container; the padding itself remains host-owned.
		if (binding != null) binding.displayableContainer.setBackgroundColor(background);
	}

	private void hideSoftInput() {
		if (inputMethodManager != null) {
			IBinder windowToken = binding.displayableContainer.getWindowToken();
			if (windowToken != null) {
				inputMethodManager.hideSoftInputFromWindow(windowToken, 0);
			}
		}
	}

	/**
	 * The Compose host menu owns a separate dialog window. Post the legacy IME toggle until that
	 * window has been dismissed so the Canvas/GLSurfaceView can regain focus and expose its existing
	 * input connection. The delayed call intentionally keeps the old toggle semantics.
	 */
	private void showImeKeyboardAfterMenuDismissal() {
		if (inputMethodManager == null || binding == null) {
			return;
		}
		int request = ++imeToggleRequest;
		binding.displayableContainer.postDelayed(
			() -> requestImeKeyboardWhenReady(request, 0), IME_REQUEST_RETRY_DELAY_MILLIS);
	}

	private void requestImeKeyboardWhenReady(int request, int attempt) {
		if (request != imeToggleRequest || isFinishing() || isDestroyed()
				|| !(current instanceof Canvas)) {
			return;
		}
		View inputTarget = findCanvasSurface(binding.displayableContainer);
		if (inputTarget == null) {
			inputTarget = binding.displayableContainer;
		}
		if (!binding.getRoot().hasWindowFocus() || !inputTarget.isShown()
				|| inputTarget.getWindowToken() == null) {
			retryImeKeyboardRequest(request, attempt);
			return;
		}
		View target = inputTarget;
		if (!target.requestFocus() || !target.isFocused()) {
			retryImeKeyboardRequest(request, attempt);
			return;
		}
		target.post(() -> {
			if (request != imeToggleRequest || isFinishing() || isDestroyed()
					|| !(current instanceof Canvas) || !binding.getRoot().hasWindowFocus()
					|| !target.isFocused()) {
				if (request == imeToggleRequest) {
					retryImeKeyboardRequest(request, attempt);
				}
				return;
			}
			IBinder windowToken = target.getWindowToken();
			if (windowToken == null) {
				retryImeKeyboardRequest(request, attempt);
				return;
			}
			inputMethodManager.restartInput(target);
			boolean imeVisible = lastWindowInsets != null
					&& lastWindowInsets.isVisible(WindowInsetsCompat.Type.ime());
			if (imeVisible) {
				inputMethodManager.hideSoftInputFromWindow(windowToken, 0);
			} else {
				inputMethodManager.showSoftInput(target, InputMethodManager.SHOW_IMPLICIT);
				getInsetsController().show(WindowInsetsCompat.Type.ime());
			}
		});
	}

	private void retryImeKeyboardRequest(int request, int attempt) {
		if (attempt < MAX_IME_REQUEST_ATTEMPTS && request == imeToggleRequest
				&& binding != null) {
			binding.displayableContainer.postDelayed(
					() -> requestImeKeyboardWhenReady(request, attempt + 1),
					IME_REQUEST_RETRY_DELAY_MILLIS);
		}
	}

	@Override
	public void onWindowFocusChanged(boolean hasFocus) {
		super.onWindowFocusChanged(hasFocus);
		if (!hasFocus && controllerInputRouter != null) {
			controllerInputRouter.clear();
		}
		if (hasFocus && current instanceof Canvas) {
			applySystemUi(getRuntimeChrome(current), current);
		}
	}

	private void updateRecentTaskDescription() {
		String label = appName == null || appName.isEmpty()
				? getString(R.string.app_name) : appName;
		setTaskDescription(new ActivityManager.TaskDescription(label));
	}

	@SuppressLint("SourceLockedOrientationActivity")
	private void setOrientation(int orientation) {
		setRequestedOrientation(switch (orientation) {
			case ORIENTATION_DEFAULT -> SCREEN_ORIENTATION_UNSPECIFIED;
			case ORIENTATION_AUTO -> SCREEN_ORIENTATION_FULL_SENSOR;
			case ORIENTATION_PORTRAIT -> SCREEN_ORIENTATION_SENSOR_PORTRAIT;
			case ORIENTATION_LANDSCAPE -> SCREEN_ORIENTATION_SENSOR_LANDSCAPE;
			default -> SCREEN_ORIENTATION_UNSPECIFIED;
		});
	}

	private void applyVirtualKeyboardOrientationPolicy(@Nullable VirtualKeyboard vk) {
		switch (VirtualKeyboardOrientationPolicy.resolve(
				orientationLocked, vk != null && vk.isPhone())) {
			case KEEP_CURRENT -> {
				// Runtime Orientation Lock owns requestedOrientation until explicitly disabled.
			}
			case PHONE_PORTRAIT -> setOrientation(ORIENTATION_PORTRAIT);
			case MIDLET_POLICY -> {
				if (microLoader != null) setOrientation(microLoader.getOrientation());
			}
		}
	}

	private void loadMIDlet() {
		Map<String, String> midlets;
		try {
			midlets = microLoader.loadMIDletList();
		} catch (IOException e) {
			e.printStackTrace();
			showErrorDialog(getString(R.string.runtime_midlet_list_failed));
			return;
		}
		int size = midlets.size();
		String[] midletsNameArray = midlets.values().toArray(new String[0]);
		String[] midletsClassArray = midlets.keySet().toArray(new String[0]);
		if (size == 0) {
			showErrorDialog(getString(R.string.runtime_no_midlets));
		} else if (size == 1) {
			noteLaunchedSuite(midletsClassArray[0]);
			microLoader.loadMidlet(midletsClassArray[0], appName);
		} else {
			String requestedClass = getIntent().getStringExtra(KEY_MIDLET_CLASS);
			if (requestedClass != null && midlets.containsKey(requestedClass)) {
				noteLaunchedSuite(requestedClass);
				microLoader.loadMidlet(requestedClass, appName);
			} else {
				showMidletDialog(midletsNameArray, midletsClassArray);
			}
		}
	}

	private void showMidletDialog(String[] names, final String[] classes) {
		pendingMidletClasses = classes.clone();
		if (runtimeMenuController != null) {
			runtimeMenuController.showMidletDialog(names.clone());
		} else {
			pendingMidletClasses = null;
			if (!MidletThread.destroyApp(true)) {
				finishUnstartedRuntime(true);
			}
		}
	}

    Runnable showFilePermissionPrompt(boolean write, MidletPermissionManager.Choice onChoice) {
        return runtimeMenuController == null ? null
                : runtimeMenuController.showFilePermissionPrompt(write, onChoice);
    }

	void showErrorDialog(String message) {
		if (runtimeMenuController != null) {
			runtimeMenuController.showErrorDialog(message);
		} else if (!MidletThread.destroyApp(true)) {
			finishUnstartedRuntime(true);
		}
	}

	private float getToolBarHeight() {
		TypedValue typedValue = new TypedValue();
		if (getTheme().resolveAttribute(android.R.attr.actionBarSize, typedValue, true)) {
			return typedValue.getDimension(getResources().getDisplayMetrics());
		}
		return 0;
	}

	private void applySystemUi(GuestWindowPolicy.Chrome chrome) {
		applySystemUi(chrome, current);
	}

	private void applySystemUi(GuestWindowPolicy.Chrome chrome, @Nullable Displayable displayable) {
		RuntimeSystemBarController.apply(
				getWindow(), chrome.statusBarVisible, chrome.navigationBarVisible);
		applyGuestInsets(displayable);
	}

	private WindowInsetsControllerCompat getInsetsController() {
		return WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
	}

	private void refreshRuntimeChrome() {
		GuestWindowPolicy.Chrome chrome = getRuntimeChrome(current);
		applySystemUi(chrome, current);
		updateRuntimeMenuState(current);
		ViewCompat.requestApplyInsets(binding.getRoot());
	}

	private void configureDisplayCutoutWindow() {
		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return;
		WindowManager.LayoutParams attributes = getWindow().getAttributes();
		int mode = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
				? WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
				: WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
		if (attributes.layoutInDisplayCutoutMode != mode) {
			attributes.layoutInDisplayCutoutMode = mode;
			getWindow().setAttributes(attributes);
		}
	}

	/** Window fills the display; toolbar controls and guest content own independent safe bounds. */
	private void applyGuestInsets(@Nullable Displayable displayable) {
		if (binding == null) return;
		GuestWindowPolicy.Chrome chrome = getRuntimeChrome(displayable);
		int toolbarHeight = getRuntimeToolbarHeight(chrome);
		if (lastWindowInsets == null || binding.getRoot().getWidth() == 0) {
			setRuntimeToolbarHeight(toolbarHeight);
			return;
		}
		View decor = getWindow().getDecorView();
		int windowWidth = decor.getWidth();
		int windowHeight = decor.getHeight();
		int[] rootLocation = new int[2];
		binding.getRoot().getLocationInWindow(rootLocation);
		int rootLeft = rootLocation[0];
		int rootTop = rootLocation[1];
		int rootWidth = binding.getRoot().getWidth();
		int rootHeight = binding.getRoot().getHeight();
		Insets cutout = lastWindowInsets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.displayCutout());
		Insets waterfall = lastWindowInsets.getDisplayCutout() == null ? Insets.NONE
				: lastWindowInsets.getDisplayCutout().getWaterfallInsets();
		Insets physical = Insets.max(cutout, waterfall);
		Insets caption = lastWindowInsets.getInsets(WindowInsetsCompat.Type.captionBar());
		Insets statusBar = chrome.statusBarVisible
				? lastWindowInsets.getInsets(WindowInsetsCompat.Type.statusBars()) : Insets.NONE;
		Insets bars = chrome.canvas ? Insets.max(caption, statusBar) : Insets.max(caption,
				lastWindowInsets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.systemBars()));
		// The toolbar background occupies the cutout area. Only its contents avoid
		// intersecting cutout rectangles; a notch must not become an extra top row.
		Insets hostSafe = Insets.max(waterfall, bars);
		GuestWindowPolicy.Padding toolbarPadding = GuestWindowPolicy.paddingForBounds(
				windowWidth, windowHeight, rootLeft, rootTop, rootWidth, rootHeight,
				hostSafe.left, hostSafe.top, hostSafe.right, 0);
		// Corners protect the centered text/icon band, not the empty top of their touch rectangles.
		int contentBandHeight = Math.min(toolbarHeight, Math.round(24
				* getResources().getDisplayMetrics().density * getResources().getConfiguration().fontScale));
		int contentBandTop = rootTop + toolbarPadding.top + (toolbarHeight - contentBandHeight) / 2;
		Insets rounded = roundedHorizontalInsets(contentBandTop, contentBandTop + contentBandHeight, windowWidth);
		if (runtimeMenuController != null) {
			runtimeMenuController.updateToolbarInsets(toolbarPadding.left, toolbarPadding.top, toolbarPadding.right, 0);
			runtimeMenuController.updateToolbarRoundedInsets(Math.max(0, rounded.left - rootLeft),
					Math.max(0, rootLeft + rootWidth - windowWidth + rounded.right));
			runtimeMenuController.updateToolbarCutouts(toolbarCutoutBounds(rootLeft,
					rootTop + toolbarPadding.top, toolbarHeight));
		}
		int totalToolbarHeight = chrome.toolbarVisible ? toolbarHeight + toolbarPadding.top : 0;
		setRuntimeToolbarHeight(totalToolbarHeight);

		Insets guestSafe = chrome.cutoutAllowed ? bars : Insets.max(physical, bars);
		if (!chrome.canvas) {
			guestSafe = Insets.max(guestSafe, lastWindowInsets.getInsets(WindowInsetsCompat.Type.ime()));
		}
		GuestWindowPolicy.Padding guest = GuestWindowPolicy.paddingForBounds(windowWidth, windowHeight,
				rootLeft, rootTop + totalToolbarHeight, rootWidth, Math.max(1, rootHeight - totalToolbarHeight),
				guestSafe.left, guestSafe.top, guestSafe.right, guestSafe.bottom);
		setPaddingIfChanged(binding.displayableContainer, guest.left, guest.top, guest.right, guest.bottom);
		updateOverlayLocation();
	}

	/** Horizontal cutout obstacles for the toolbar row, in toolbar-local physical pixels. */
	private int[] toolbarCutoutBounds(int toolbarLeft, int rowTop, int rowHeight) {
		if (lastWindowInsets.getDisplayCutout() == null) return new int[0];
		List<Rect> rectangles = lastWindowInsets.getDisplayCutout().getBoundingRects();
		int[] bounds = new int[rectangles.size() * 2];
		int count = 0;
		for (Rect rectangle : rectangles) {
			if (rectangle.top < rowTop + rowHeight && rectangle.bottom > rowTop) {
				bounds[count++] = rectangle.left - toolbarLeft;
				bounds[count++] = rectangle.right - toolbarLeft;
			}
		}
		return java.util.Arrays.copyOf(bounds, count);
	}

	private Insets roundedHorizontalInsets(int bandTop, int bandBottom, int windowWidth) {
		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return Insets.NONE;
		WindowInsets insets = getWindow().getDecorView().getRootWindowInsets();
		if (insets == null) return Insets.NONE;
		int left = 0;
		int right = 0;
		int[] positions = {RoundedCorner.POSITION_TOP_LEFT, RoundedCorner.POSITION_TOP_RIGHT,
				RoundedCorner.POSITION_BOTTOM_LEFT, RoundedCorner.POSITION_BOTTOM_RIGHT};
		for (int position : positions) {
			RoundedCorner corner = insets.getRoundedCorner(position);
			if (corner == null) continue;
			boolean top = position == RoundedCorner.POSITION_TOP_LEFT || position == RoundedCorner.POSITION_TOP_RIGHT;
			boolean atLeft = position == RoundedCorner.POSITION_TOP_LEFT || position == RoundedCorner.POSITION_BOTTOM_LEFT;
			Point center = corner.getCenter();
			int clearance = GuestWindowPolicy.roundedCornerClearance(corner.getRadius(), center.y,
					bandTop, bandBottom, top);
			if (clearance == 0) continue;
			if (atLeft) left = Math.max(left, center.x - corner.getRadius() + clearance);
			else right = Math.max(right, windowWidth - center.x - corner.getRadius() + clearance);
		}
		return Insets.of(Math.max(0, left), 0, Math.max(0, right), 0);
	}

	private static void setPaddingIfChanged(View view, int left, int top, int right, int bottom) {
		if (view.getPaddingLeft() != left || view.getPaddingTop() != top
				|| view.getPaddingRight() != right || view.getPaddingBottom() != bottom) {
			view.setPadding(left, top, right, bottom);
		}
	}

	private void updateOverlayLocation() {
		if (binding == null || !binding.displayableContainer.isLaidOut() || !binding.overlay.isLaidOut()) {
			return;
		}
		View anchor = current instanceof Canvas
				? findCanvasSurface(binding.displayableContainer)
				: binding.displayableContainer;
		if (anchor == null || !anchor.isLaidOut()) {
			return;
		}
		if (overlayAnchor != anchor) {
			if (overlayAnchor != null) {
				overlayAnchor.removeOnLayoutChangeListener(overlayAnchorLayoutListener);
			}
			overlayAnchor = anchor;
			anchor.addOnLayoutChangeListener(overlayAnchorLayoutListener);
		}
		int[] containerLocation = new int[2];
		int[] overlayLocation = new int[2];
		anchor.getLocationOnScreen(containerLocation);
		binding.overlay.getLocationOnScreen(overlayLocation);
		binding.overlay.setLocation(
				containerLocation[0] - overlayLocation[0],
				containerLocation[1] - overlayLocation[1]);
		scheduleVirtualKeyboardEditorChromeUpdate();
	}

	@Nullable
	private static SurfaceView findCanvasSurface(@NonNull View view) {
		if (view instanceof SurfaceView surfaceView) {
			return surfaceView;
		}
		if (view instanceof ViewGroup group) {
			for (int i = 0; i < group.getChildCount(); i++) {
				SurfaceView surfaceView = findCanvasSurface(group.getChildAt(i));
				if (surfaceView != null) {
					return surfaceView;
				}
			}
		}
		return null;
	}

	public void setCurrent(Displayable displayable, long requestGeneration, int tabId) {
		synchronized (displayRequestLock) {
			if (ContextHolder.getActivity() != this
					|| requestGeneration <= displayRequestGeneration) {
				return;
			}
			current = displayable;
			displayRequestGeneration = requestGeneration;
			displayRequestTabId = tabId;
			// Post while holding the request lock so accepted generations enter the UI queue in order.
			ViewHandler.postEvent(new SetCurrentEvent(displayable, requestGeneration, tabId));
		}
	}

	private boolean ownsDisplayRequest(long requestGeneration) {
		synchronized (displayRequestLock) {
			return ContextHolder.getActivity() == this
					&& displayRequestGeneration == requestGeneration;
		}
	}

	/** Marks an explicit browser/other-app destination so runtime departure cannot steal foreground. */
	public void beginExternalAndroidHandoff() {
		externalAndroidHandoff = true;
	}

	/** Rolls back the handoff marker when Android rejects the external launch. */
	public void cancelExternalAndroidHandoff() {
		externalAndroidHandoff = false;
	}

	public Displayable getCurrent() {
		return current;
	}

	public boolean isVisible() {
		return getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.STARTED);
	}

    /** Route host-owned Java ME package decisions through the existing Material 3 runtime surface. */
    @Nullable
    public Runnable showPlatformPackageChoice(Runnable onInstall, Runnable onBrowser,
            Runnable onCancel) {
        return runtimeMenuController == null ? null
                : runtimeMenuController.showPlatformPackageChoice(onInstall, onBrowser, onCancel);
    }

	public void showExitConfirmation() {
		if (runtimeMenuController != null) {
			runtimeMenuController.showExitConfirmation();
		}
	}

	private void restartMIDlet() {
		if (ContextHolder.getActivity() != this || isFinishing() || isDestroyed()
				|| !MidletThread.hasRuntimeHeap()) return;
		// A fresh Java ME heap requires the existing cross-process replacement handoff.
		Intent launch = new Intent(getIntent()).setClass(this, MicroActivity.class);
		requestRuntimeReplacement(launch);
	}

	private void requestRuntimeReplacement(@NonNull Intent launch) {
		Messenger control = new Messenger(new Handler(Looper.getMainLooper(), message -> {
			if (message.what == RuntimeReplacementActivity.STOP_RUNTIME) {
				MidletThread.forceStopForReplacement();
			}
			return true;
		}));
		startActivity(new Intent(this, RuntimeReplacementActivity.class)
				.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP)
				.putExtra(RuntimeReplacementActivity.EXTRA_LAUNCH, launch)
				.putExtra(RuntimeReplacementActivity.EXTRA_CONTROL, control));
		finish();
	}

	@Override
	public boolean dispatchKeyEvent(KeyEvent event) {
		if (controllerInputRouter != null && controllerInputRouter.onKeyEvent(event)) {
			return true;
		}
		// KEYCODE_MENU is a host command, not a guest Canvas key. SurfaceView consumes the
		// event before Activity.onKeyLongPress() on recent Android releases, so handle the
		// tracking sequence here before dispatching to the Canvas child.
		if (event.getKeyCode() == KeyEvent.KEYCODE_MENU) {
			if (event.getAction() == KeyEvent.ACTION_DOWN) {
				if (event.getRepeatCount() == 0) {
					menuKeyLongPressHandled = false;
					event.startTracking();
					return true;
				}
				if (event.isLongPress()) {
					menuKeyLongPressHandled = true;
					return onKeyLongPress(event.getKeyCode(), event);
				}
			} else if (event.getAction() == KeyEvent.ACTION_UP) {
				if (menuKeyLongPressHandled) {
					menuKeyLongPressHandled = false;
					return true;
				}
				return onKeyUp(event.getKeyCode(), event);
			}
			return true;
		}
		return super.dispatchKeyEvent(event);
	}

	/** Routes only controller-owned keys from a Compose dialog window. */
	public boolean dispatchControllerKeyEventFromDialog(@NonNull KeyEvent event) {
		return controllerInputRouter != null && controllerInputRouter.onDialogKeyEvent(event);
	}

	/** Routes controller axis/HAT input from a dialog window without stealing other motion. */
	public boolean dispatchControllerGenericMotionEventFromDialog(@NonNull MotionEvent event) {
		return controllerInputRouter != null && controllerInputRouter.onDialogGenericMotionEvent(event);
	}

	private void beginControllerHostTargetChange() {
		if (controllerInputRouter != null) controllerInputRouter.onHostTargetChanging();
		controllerTargetGeneration = controllerTargetGeneration == Long.MAX_VALUE
				? 1L : controllerTargetGeneration + 1L;
		scheduleVirtualKeyboardEditorChromeUpdate();
	}

	@Override
	public boolean dispatchGenericMotionEvent(MotionEvent event) {
		if (controllerInputRouter != null && controllerInputRouter.onGenericMotionEvent(event)) {
			return true;
		}
		return super.dispatchGenericMotionEvent(event);
	}

	@Override
	public void openOptionsMenu() {
		if (runtimeMenuController != null) {
			runtimeMenuController.openMenu();
			if (controllerInputRouter != null) controllerInputRouter.onHostModalChanged(true);
		} else {
			super.openOptionsMenu();
		}
	}

	@Override
	public void closeOptionsMenu() {
		if (runtimeMenuController != null) {
			runtimeMenuController.closeMenu();
			if (controllerInputRouter != null) controllerInputRouter.onHostModalChanged(false);
		} else {
			super.closeOptionsMenu();
		}
	}

	@Override
	public boolean onKeyLongPress(int keyCode, KeyEvent event) {
		if (keyCode == menuKey || keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_MENU) {
			toggleRuntimeMenuFromInput();
			return true;
		}
		return super.onKeyLongPress(keyCode, event);
	}

	@Override
	public boolean onKeyDown(int keyCode, KeyEvent event) {
		if (keyCode == KeyEvent.KEYCODE_MENU) {
			return false;
		}
		return super.onKeyDown(keyCode, event);
	}

	@Override
	public boolean onKeyUp(int keyCode, KeyEvent event) {
		boolean shortPress =
				(event.getFlags() & (KeyEvent.FLAG_LONG_PRESS | KeyEvent.FLAG_CANCELED)) == 0;
		if (keyCode == KeyEvent.KEYCODE_BACK && shortPress &&
				!isRuntimeMenuVisible() && isVirtualKeyboardLayoutEditing()) {
			requestFinishVirtualKeyboardEdit();
			return true;
		}
		if ((keyCode == menuKey || keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_MENU)
				&& shortPress) {
			toggleRuntimeMenuFromInput();
			return true;
		}
		return super.onKeyUp(keyCode, event);
	}

	private boolean isRuntimeMenuVisible() {
		return runtimeMenuController != null && runtimeMenuController.isMenuVisible();
	}

	private void toggleRuntimeMenuFromInput() {
		if (isRuntimeMenuVisible()) {
			closeOptionsMenu();
		} else {
			openOptionsMenu();
		}
	}

	private void toggleOrientationLock() {
		if (orientationLocked) {
			orientationLocked = false;
			applyVirtualKeyboardOrientationPolicy(ContextHolder.getVk());
		} else {
			setRequestedOrientation(SCREEN_ORIENTATION_LOCKED);
			orientationLocked = true;
		}
		updateRuntimeMenuState(current);
	}

	private void startVirtualKeyboardLayoutEdit() {
		VirtualKeyboard vk = ContextHolder.getVk();
		if (vk == null) return;
		if (virtualKeyboardEditTransaction == null) {
			virtualKeyboardEditTransaction =
					new VirtualKeyboardEditTransaction(vk.captureLayoutEditState());
			layoutEditorPanelPlacement = null;
			layoutEditorPanelBounds = null;
			vk.resetLayoutEditorTools();
			binding.setLayoutEditSnapEnabled(vk.isEditorSnapGridEnabled() || vk.isEditorSnapControlsEnabled());
			binding.setLayoutEditGroupEnabled(vk.isEditorGroupResizeEnabled());
		}
		vk.setLayoutEditMode(VirtualKeyboard.LAYOUT_KEYS);
		updateRuntimeMenuState(current);
		scheduleVirtualKeyboardEditorChromeUpdate();
	}

	private boolean isVirtualKeyboardLayoutEditing() {
		VirtualKeyboard vk = ContextHolder.getVk();
		return virtualKeyboardEditTransaction != null &&
				virtualKeyboardEditTransaction.isActive() &&
				vk != null && vk.getLayoutEditMode() != VirtualKeyboard.LAYOUT_EOF;
	}

	private void requestFinishVirtualKeyboardEdit() {
		VirtualKeyboard vk = ContextHolder.getVk();
		VirtualKeyboardEditTransaction transaction = virtualKeyboardEditTransaction;
		if (vk == null || transaction == null || !transaction.isActive() ||
				vk.getLayoutEditMode() == VirtualKeyboard.LAYOUT_EOF) {
			return;
		}
		if (transaction.requestFinish(vk.captureLayoutEditState()) ==
				VirtualKeyboardEditTransaction.FinishRequest.CLEAN) {
			finishCleanVirtualKeyboardEdit(vk);
			return;
		}
		if (runtimeMenuController == null) {
			transaction.continueEditing();
			return;
		}
		hideVirtualKeyboardEditorPanel();
		runtimeMenuController.showFinishVirtualKeyboardEdit(
				resolveRuntimePresetUpdateTarget());
	}

	private void finishCleanVirtualKeyboardEdit(VirtualKeyboard vk) {
		vk.setLayoutEditMode(VirtualKeyboard.LAYOUT_EOF);
		clearVirtualKeyboardEditTransaction();
		toast(R.string.layout_edit_finished);
		updateRuntimeMenuState(current);
	}

	private void saveVirtualKeyboardEdit(@Nullable String updateTarget) {
		VirtualKeyboard vk = ContextHolder.getVk();
		VirtualKeyboardEditTransaction transaction = virtualKeyboardEditTransaction;
		if (vk == null || transaction == null || !transaction.isActive()) return;
		VirtualKeyboardSaveResult[] saveResult = new VirtualKeyboardSaveResult[1];
		if (!transaction.commitSave(() -> {
			saveResult[0] = applyVirtualKeyboardSave(updateTarget);
			return saveResult[0].isLayoutCommitted();
		})) {
			toast(R.string.virtual_controls_save_failed);
			updateRuntimeMenuState(current);
			scheduleVirtualKeyboardEditorChromeUpdate();
			return;
		}
		vk.setLayoutEditMode(VirtualKeyboard.LAYOUT_EOF);
		clearVirtualKeyboardEditTransaction();
		if (!showVirtualKeyboardSaveWarnings(saveResult[0], updateTarget)) {
			toast(R.string.layout_edit_finished);
		}
		updateRuntimeMenuState(current);
	}

	private void discardVirtualKeyboardEdit() {
		VirtualKeyboard vk = ContextHolder.getVk();
		VirtualKeyboardEditTransaction transaction = virtualKeyboardEditTransaction;
		if (vk == null || transaction == null || !transaction.isActive()) return;
		VirtualKeyboardLayoutEditState baseline = transaction.discard();
		vk.restoreLayoutEditState(baseline);
		applyVirtualKeyboardOrientationPolicy(vk);
		vk.setLayoutEditMode(VirtualKeyboard.LAYOUT_EOF);
		clearVirtualKeyboardEditTransaction();
		toast(R.string.layout_edit_finished);
		updateRuntimeMenuState(current);
	}

	private void continueVirtualKeyboardEdit() {
		VirtualKeyboardEditTransaction transaction = virtualKeyboardEditTransaction;
		if (transaction == null || !transaction.isActive()) return;
		transaction.continueEditing();
		updateRuntimeMenuState(current);
		scheduleVirtualKeyboardEditorChromeUpdate();
	}

	private void clearVirtualKeyboardEditTransaction() {
		virtualKeyboardEditTransaction = null;
		layoutEditorPanelPlacement = null;
		layoutEditorPanelBounds = null;
		hideVirtualKeyboardEditorPanel();
	}

	private void scheduleVirtualKeyboardEditorChromeUpdate() {
		if (binding == null) return;
		binding.getRoot().removeCallbacks(virtualKeyboardEditorChromeUpdate);
		binding.getRoot().post(virtualKeyboardEditorChromeUpdate);
	}

	private void refreshVirtualKeyboardEditorChrome() {
		if (binding == null || !isVirtualKeyboardLayoutEditing() ||
				(virtualKeyboardEditTransaction != null &&
						virtualKeyboardEditTransaction.isFinishPending()) ||
				isRuntimeMenuVisible() ||
				!(current instanceof Canvas)) {
			hideVirtualKeyboardEditorPanel();
			return;
		}
		VirtualKeyboard vk = ContextHolder.getVk();
		View anchor = overlayAnchor;
		View root = binding.getRoot();
		if (vk == null || anchor == null || !anchor.isLaidOut() || !root.isLaidOut() ||
				vk.isLayoutManipulationActive()) {
			hideVirtualKeyboardEditorPanel();
			return;
		}

		RectF localEditorBounds = vk.getLayoutEditBounds();
		if (localEditorBounds == null || localEditorBounds.width() <= 0.0f ||
				localEditorBounds.height() <= 0.0f) {
			hideVirtualKeyboardEditorPanel();
			return;
		}

		int[] anchorLocation = new int[2];
		int[] rootLocation = new int[2];
		anchor.getLocationOnScreen(anchorLocation);
		root.getLocationOnScreen(rootLocation);
		float offsetX = anchorLocation[0] - rootLocation[0];
		float offsetY = anchorLocation[1] - rootLocation[1];

		RectF editorBounds = new RectF(localEditorBounds);
		editorBounds.offset(offsetX, offsetY);
		if (!editorBounds.intersect(0.0f, 0.0f, root.getWidth(), root.getHeight()) ||
				editorBounds.width() <= 0.0f || editorBounds.height() <= 0.0f) {
			hideVirtualKeyboardEditorPanel();
			return;
		}

		EditorDonePlacement.Box usable = toPlacementBox(editorBounds);
		if (layoutEditorPanelBounds != null &&
				(Math.abs(layoutEditorPanelBounds.width() - usable.width()) > 0.5f ||
						Math.abs(layoutEditorPanelBounds.height() - usable.height()) > 0.5f)) {
			// Orientation/viewport-size changes get a fresh spatial choice; semantic baseline stays.
			layoutEditorPanelPlacement = null;
		}
		layoutEditorPanelBounds = usable;

		List<EditorDonePlacement.Box> obstacles = new ArrayList<>();
		for (RectF localControl : vk.getVisibleLayoutControlBounds()) {
			RectF control = new RectF(localControl);
			control.offset(offsetX, offsetY);
			obstacles.add(toPlacementBox(control));
		}

		View panel = binding.layoutEditPanel;
		panel.measure(
				View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
				View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
		float desiredWidth = Math.max(panel.getMeasuredWidth(), dpToPx(200));
		float desiredHeight = Math.max(panel.getMeasuredHeight(), dpToPx(105));
		EditorDonePlacement.Box placement = EditorDonePlacement.place(
				usable,
				desiredWidth,
				desiredHeight,
				dpToPx(10),
				obstacles,
				layoutEditorPanelPlacement);
		if (placement == null) {
			hideVirtualKeyboardEditorPanel();
			return;
		}

		FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) panel.getLayoutParams();
		params.width = Math.max(1, Math.round(placement.width()));
		params.height = Math.max(1, Math.round(placement.height()));
		panel.setLayoutParams(params);
		panel.setX(placement.left);
		panel.setY(placement.top);
		panel.setEnabled(true);
		panel.setVisibility(View.VISIBLE);
		layoutEditorPanelPlacement = placement;
	}

	private void hideVirtualKeyboardEditorPanel() {
		if (binding == null) return;
		binding.layoutEditPanel.setEnabled(false);
		binding.layoutEditPanel.setVisibility(View.GONE);
	}

	private EditorDonePlacement.Box toPlacementBox(RectF rect) {
		return new EditorDonePlacement.Box(rect.left, rect.top, rect.right, rect.bottom);
	}

	private int dpToPx(int value) {
		return Math.round(TypedValue.applyDimension(
				TypedValue.COMPLEX_UNIT_DIP,
				value,
				getResources().getDisplayMetrics()));
	}

	private void takeScreenshot() {
		microLoader.takeScreenshot(current, path -> {
			toast(getString(R.string.screenshot_saved_path, path));
			MediaScannerConnection.scanFile(MicroActivity.this, new String[]{path}, null, null);
		}, error -> {
			error.printStackTrace();
			toast(R.string.screenshot_save_failed);
		});
	}

	private boolean logSaveRunning;

	private void saveLog() {
		if (logSaveRunning) return;
		logSaveRunning = true;
		new Thread(() -> {
			ManualLogCapture.Result result = ManualLogCapture.save(getApplicationContext());
			runOnUiThread(() -> {
				logSaveRunning = false;
				if (isFinishing() || isDestroyed()) return;
				if (result.saved()) {
					toast(getString(result.status == ManualLogCapture.Status.PARTIAL
							? R.string.log_save_partial : R.string.log_save_success,
							result.fileName));
				} else {
					toast(result.status == ManualLogCapture.Status.EMPTY
							? R.string.log_save_empty : result.status == ManualLogCapture.Status.TIMEOUT
							? R.string.log_save_timeout : R.string.log_save_failed);
				}
			});
		}, "JLP-save-runtime-log").start();
	}

	private void showEditorSnapMenu() {
		VirtualKeyboard keyboard = ContextHolder.getVk();
		if (keyboard == null || !isVirtualKeyboardLayoutEditing()) return;
		PopupMenu menu = new PopupMenu(this, binding.layoutEditSnap);
		menu.getMenu().add(0, 1, 0, R.string.layout_editor_snap_grid)
				.setCheckable(true).setChecked(keyboard.isEditorSnapGridEnabled());
		menu.getMenu().add(0, 2, 1, R.string.layout_editor_snap_controls)
				.setCheckable(true).setChecked(keyboard.isEditorSnapControlsEnabled());
		boolean hasSnapSource = keyboard.isEditorSnapGridEnabled() ||
				keyboard.isEditorSnapControlsEnabled();
		menu.getMenu().add(0, 3, 2, R.string.layout_editor_snap_resize)
				.setCheckable(true).setChecked(keyboard.isEditorSnapResizeEnabled())
				.setEnabled(hasSnapSource);
		menu.setOnMenuItemClickListener(item -> {
			if (item.getItemId() == 1) {
				boolean enabled = !keyboard.isEditorSnapGridEnabled();
				keyboard.setEditorSnapGridEnabled(enabled);
				toast(enabled ? R.string.layout_editor_snap_grid_on : R.string.layout_editor_snap_grid_off);
			} else if (item.getItemId() == 2) {
				boolean enabled = !keyboard.isEditorSnapControlsEnabled();
				keyboard.setEditorSnapControlsEnabled(enabled);
				toast(enabled ? R.string.layout_editor_snap_controls_on : R.string.layout_editor_snap_controls_off);
			} else if (item.getItemId() == 3) {
				boolean enabled = !keyboard.isEditorSnapResizeEnabled();
				keyboard.setEditorSnapResizeEnabled(enabled);
				toast(enabled ? R.string.layout_editor_snap_resize_on : R.string.layout_editor_snap_resize_off);
			} else {
				return false;
			}
			binding.setLayoutEditSnapEnabled(
					keyboard.isEditorSnapGridEnabled() || keyboard.isEditorSnapControlsEnabled());
			return true;
		});
		menu.show();
	}

	private void showEditorGridSizeMenu() {
		VirtualKeyboard keyboard = ContextHolder.getVk();
		if (keyboard == null || !isVirtualKeyboardLayoutEditing()) return;
		PopupMenu menu = new PopupMenu(this, binding.layoutEditGridSize);
		int[] sizes = {
				VirtualKeyboard.EDITOR_GRID_COARSE,
				VirtualKeyboard.EDITOR_GRID_NORMAL,
				VirtualKeyboard.EDITOR_GRID_FINE
		};
		int[] labels = {
				R.string.layout_editor_grid_coarse,
				R.string.layout_editor_grid_normal,
				R.string.layout_editor_grid_fine
		};
		for (int i = 0; i < sizes.length; i++) {
			menu.getMenu().add(0, sizes[i], i, labels[i])
					.setCheckable(true).setChecked(keyboard.getEditorGridDivisions() == sizes[i]);
		}
		menu.setOnMenuItemClickListener(item -> {
			keyboard.setEditorGridDivisions(item.getItemId());
			return true;
		});
		menu.show();
	}

	private void showControlsDialog() {
		final VirtualKeyboard vk = ContextHolder.getVk();
		if (vk == null || runtimeMenuController == null) {
			return;
		}
		boolean[] hidden = vk.getKeysVisibility();
		runtimeMenuController.showControls(vk.getKeyNames(), hidden);
	}

	private void showSaveVkAlert() {
		if (ContextHolder.getVk() != null && runtimeMenuController != null) {
			runtimeMenuController.showSaveVirtualKeyboard(resolveRuntimePresetUpdateTarget());
		}
	}

	private void showSetLayoutDialog() {
		final VirtualKeyboard vk = ContextHolder.getVk();
		if (vk == null || runtimeMenuController == null) {
			return;
		}
		// Resolve on every open so a runtime Activity never caches a renamed/deleted source.
		String updateTarget = resolveRuntimePresetUpdateTarget();
		if (isVirtualKeyboardLayoutEditing()) {
			// Layout templates are in-memory editor changes while an edit transaction is active.
			updateTarget = null;
		}
		runtimeMenuController.showLayoutSelection(
				getResources().getStringArray(R.array.PREF_VK_TYPE_ENTRIES),
				vk.getLayout(),
				updateTarget);
	}

	private void applyHiddenButtons(boolean[] changed) {
		VirtualKeyboard vk = ContextHolder.getVk();
		if (vk == null || changed == null) {
			return;
		}
		boolean[] states = vk.getKeysVisibility();
		if (!RuntimeVirtualKeyboardPersistence.hiddenButtonsChanged(states, changed)) {
			return;
		}
		vk.setKeysVisibility(changed.clone());
		if (isVirtualKeyboardLayoutEditing()) {
			scheduleVirtualKeyboardEditorChromeUpdate();
		} else {
			showSaveVkAlert();
		}
	}

	private VirtualKeyboardSaveResult applyVirtualKeyboardSave(@Nullable String updateTarget) {
		VirtualKeyboard vk = ContextHolder.getVk();
		if (vk == null || presetAuthorityClient == null || expectedAppId <= 0L
				|| !vk.onLayoutChanged(VirtualKeyboard.TYPE_CUSTOM)) {
			return VirtualKeyboardSaveResult.layoutFailed();
		}
		return saveCurrentVirtualKeyboard(vk, updateTarget);
	}

	private VirtualKeyboardSaveResult saveCurrentVirtualKeyboard(
			@NonNull VirtualKeyboard vk, @Nullable String updateTarget) {
		final byte[] payload;
		try {
			payload = vk.encodeCurrentLayoutForPersistence();
		} catch (IOException | RuntimeException encodingFailure) {
			return VirtualKeyboardSaveResult.layoutFailed();
		}
		VirtualKeyboardSaveResult result = presetAuthorityClient.saveVirtualKeyboardLayout(
				appPath, expectedAppId, payload, updateTarget);
		if (result.isLayoutCommitted()) vk.onLayoutPersistenceCommitted();
		return result;
	}

	private void applyLayoutSelection(int index, @Nullable String updateTarget) {
		VirtualKeyboard vk = ContextHolder.getVk();
		if (vk == null || index < 0 || index >= getResources()
				.getStringArray(R.array.PREF_VK_TYPE_ENTRIES).length) {
			return;
		}
		if (isVirtualKeyboardLayoutEditing()) {
			vk.setLayoutForEditing(index);
			applyVirtualKeyboardOrientationPolicy(vk);
			return;
		}
		if (!RuntimeVirtualKeyboardPersistence.layoutSelectionChanged(vk.getLayout(), index)) {
			applyVirtualKeyboardOrientationPolicy(vk);
			return;
		}
		VirtualKeyboardEditTransaction selection =
				new VirtualKeyboardEditTransaction(vk.captureLayoutEditState());
		if (!vk.setLayout(index)) {
			vk.restoreLayoutEditState(selection.discard());
			toast(R.string.virtual_controls_save_failed);
			applyVirtualKeyboardOrientationPolicy(vk);
			return;
		}
		VirtualKeyboardSaveResult[] result = new VirtualKeyboardSaveResult[1];
		if (!selection.commitSave(() -> {
			result[0] = saveCurrentVirtualKeyboard(vk, updateTarget);
			return result[0].isLayoutCommitted();
		})) {
			// One-shot template selection uses the same baseline/rollback rule as the editor.
			vk.restoreLayoutEditState(selection.discard());
			toast(R.string.virtual_controls_save_failed);
		} else {
			showVirtualKeyboardSaveWarnings(result[0], updateTarget);
		}
		applyVirtualKeyboardOrientationPolicy(vk);
	}

	@Nullable
	private String resolveRuntimePresetUpdateTarget() {
		return presetAuthorityClient == null || expectedAppId <= 0L
				? null
				: presetAuthorityClient.resolveUpdateTarget(appPath, expectedAppId);
	}

	private boolean showVirtualKeyboardSaveWarnings(
			@NonNull VirtualKeyboardSaveResult result, @Nullable String updateTarget) {
		String warning = null;
		if (updateTarget != null) {
			String presetWarning = switch (result.getPresetUpdateOutcome()) {
				case FAILED -> getString(R.string.runtime_preset_update_failed, updateTarget);
				case SAVED_UNLINKED ->
						getString(R.string.runtime_preset_update_unlinked, updateTarget);
				default -> null;
			};
			if (presetWarning != null) {
				warning = warning == null ? presetWarning : warning + "\n" + presetWarning;
			}
		}
		if (warning != null) {
			toast(warning);
			return true;
		}
		return false;
	}


	@Override
	public boolean onContextItemSelected(@NonNull MenuItem item) {
		if (current instanceof Form) {
			((Form) current).contextMenuItemSelected(item);
		}

		return super.onContextItemSelected(item);
	}

	public void onActivityResult(int requestCode, int resultCode, Intent data) {
		super.onActivityResult(requestCode, resultCode, data);
		ContextHolder.notifyOnActivityResult(requestCode, resultCode, data);
	}

	public String getAppName() {
		return appName;
	}

	private boolean handleHostCommand(@NonNull HostCommand command, boolean pressed) {
		// A visible app-owned modal owns every controller command. This keeps a command from
		// falling through to a MIDlet while the runtime menu or Screen soft menu is open.
		if (runtimeMenuController != null && runtimeMenuController.isMenuVisible()) {
			return runtimeMenuController.handleHostCommand(command, pressed);
		}
		if (current instanceof Screen && ((Screen) current).isControllerModalActive()) {
			return ((Screen) current).handleHostCommand(command, pressed);
		}
		if (current instanceof Canvas && ((Canvas) current).isControllerKeypadVisible()) {
			if (pressed && (command == HostCommand.Back || command == HostCommand.OpenMenu
					|| command == HostCommand.OpenKeypad)) {
				beginControllerHostTargetChange();
			}
			return ((Canvas) current).handleHostCommand(command, pressed);
		}
		switch (command) {
			case OpenMenu:
				if (pressed) toggleRuntimeMenuFromInput();
				return true;
			case Back:
				if (pressed && current instanceof Screen && ((Screen) current).handleHostCommand(command, true)) {
					return true;
				}
				if (pressed) getOnBackPressedDispatcher().onBackPressed();
				return true;
			case Activate:
			case NavigateUp:
			case NavigateDown:
			case NavigateLeft:
			case NavigateRight:
			case NextTab:
			case PreviousTab:
				return current instanceof Screen &&
						((Screen) current).handleHostCommand(command, pressed);
			case OpenKeypad:
				if (pressed && current instanceof Canvas) {
					beginControllerHostTargetChange();
					((Canvas) current).openControllerKeypad();
				}
				return true;
			default:
				return true;
		}
	}

	public void toast(@StringRes int message) {
		toast(getString(message));
	}

	public void showRenderingNotice(@StringRes int message) {
		runOnUiThread(() -> showRenderingNoticeOnMain(getString(message)));
	}

	public void showRenderingNotice(@StringRes int message, int requestedScale, int actualScale) {
		runOnUiThread(() ->
				showRenderingNoticeOnMain(getString(message, requestedScale, actualScale)));
	}

	private void showRenderingNoticeOnMain(String message) {
		if (!isFinishing() && !isDestroyed() && runtimeNoticeController != null) {
			runtimeNoticeController.show(message, 7_000L);
		}
	}

	private void toast(String message) {
		runOnUiThread(() -> {
			if (runtimeNoticeController != null) {
				runtimeNoticeController.show(message);
			}
		});
	}

	private class SetCurrentEvent extends SimpleEvent {
		private final Displayable next;
		private final long requestGeneration;
		private final int tabId;

		private SetCurrentEvent(Displayable next, long requestGeneration, int tabId) {
			this.next = next;
			this.requestGeneration = requestGeneration;
			this.tabId = tabId;
		}

		@Override
		public void process() {
			if (!ownsDisplayRequest(requestGeneration)) {
				return;
			}
			if (tabId != displayRequestTabId
					|| tabId != MidletTabRouter.selectedTabId()) {
				// A background tab never mounts its screens; a stale queue entry from
				// before a tab switch must not replace the newly selected tab.
				return;
			}
			boolean mounted = false;
			try {
				closeOptionsMenu();
				if (controllerInputRouter != null) {
					controllerInputRouter.onTargetChanged();
				}
				Displayable previous = presentedDisplayable;
				boolean replaceMountedView = previous != next;
				if (replaceMountedView) {
					if (previous != null) {
						previous.clearDisplayableView();
					}
					binding.displayableContainer.removeAllViews();
				}
				GuestWindowPolicy.Chrome chrome = getRuntimeChrome(next);
				applySystemUi(chrome, next);
				configureDisplayCutoutWindow();
				updateRuntimeMenuState(next);
				applyGuestInsets(next);
				if (replaceMountedView && next != null) {
					binding.displayableContainer.addView(next.getDisplayableView());
				}
				presentedDisplayable = next;
				Display display = Display.getDisplay(null);
				if (display != null) display.onHostPresented(next, requestGeneration);
				refreshRuntimeBackground();
				if (next instanceof Canvas canvas) {
					canvas.updateHostColors(LegacyThemeColors.snapshot(MicroActivity.this));
				}
				// onResume may precede the first mounted guest; resolve its insets when attached.
				ViewCompat.requestApplyInsets(binding.getRoot());
				binding.displayableContainer.post(MicroActivity.this::updateOverlayLocation);
				mounted = true;
				if (display != null) display.onHostMounted(next, requestGeneration, MicroActivity.this);
			} finally {
				if (!mounted) {
					Display display = Display.getDisplay(null);
					if (display != null) {
						display.onHostMountFailed(next, requestGeneration, MicroActivity.this);
					}
				}
			}
		}
	}
}
