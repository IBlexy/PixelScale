package com.pixelscale.client.gui;

import com.pixelscale.client.config.PixelScaleAutoResolver;
import com.pixelscale.client.config.PixelScaleConfig;
import com.pixelscale.client.config.PixelScalePendingRevert;
import com.pixelscale.client.config.PixelScaleProfileCodec;
import com.pixelscale.client.config.PixelScaleSettingRegistry;
import com.pixelscale.client.config.SettingDef;
import com.pixelscale.client.diagnostics.PixelScaleBenchmarkController;
import com.pixelscale.client.diagnostics.PixelScaleDiagnostics;
import com.pixelscale.client.diagnostics.PixelScaleKnownIssues;
import com.pixelscale.client.diagnostics.PixelScaleRegressionGuard;
import com.pixelscale.client.diagnostics.PixelScaleWizardController;
import com.pixelscale.client.render.IrisCompatBridge;
import com.pixelscale.client.render.PixelScaleEngine;
import com.pixelscale.client.render.PixelScaleTelemetry;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Shared registry-driven, tabbed settings screen (plus integrated First-Run Wizard,
 * Troubleshooting, 20s Benchmark, and Profile JSON Import Preview views) across all MC versions (1.20.1 - 26.4).
 * Version adapters only supply thin rendering/scroll/close hooks via {@link ScreenDrawOps}.
 * Never calls {@code rebuildWidgets()}; updates all widgets in place via {@link #syncWidgetsFromConfig()}.
 */
public abstract class AbstractRegistryPixelScaleScreen extends Screen {
	public enum ViewMode {
		SETTINGS,
		WIZARD,
		TROUBLESHOOTING,
		BENCHMARK,
		PROFILE_IMPORT
	}

	public interface ScreenDrawOps {
		void fill(int x1, int y1, int x2, int y2, int color);

		void drawCentered(Font font, Component text, int x, int y, int color);

		void drawText(Font font, Component text, int x, int y, int color);
	}

	private static final int CONTENT_W = 316;
	private static final int HALF_W = 155;
	private static final int COL_GAP = 6;
	private static final int ROW_H = 24;
	private static final int TAB_Y = 39;
	private static final int LIST_TOP = 64;
	private static final int SUBVIEW_TOP = 42;
	private static final int LINE_H = 11;

	private static volatile ViewMode requestedInitialMode = ViewMode.SETTINGS;

	public static void requestInitialMode(ViewMode mode) {
		requestedInitialMode = (mode != null) ? mode : ViewMode.SETTINGS;
	}

	protected Screen parent;
	protected final PixelScaleConfig config = PixelScaleConfig.get();

	private final PixelScalePendingRevert pendingRevert = new PixelScalePendingRevert();
	private final Map<SettingDef.Tab, Button> tabButtons = new EnumMap<>(SettingDef.Tab.class);
	private final Map<SettingDef.Tab, List<BoundControl>> controlsByTab = new EnumMap<>(SettingDef.Tab.class);
	private final Map<SettingDef.Tab, Integer> contentHeights = new EnumMap<>(SettingDef.Tab.class);

	private ViewMode viewMode;
	private boolean openedSubViewFromSettings;

	private List<SettingDef<?>> allDefs;
	private SettingDef.Tab activeTab = SettingDef.Tab.BASIC;
	private Button profileButton;
	private int profileBaseY;
	private Button keepButton;
	private Button revertButton;
	private Button guardDisableButton;
	private Button guardKeepButton;
	private Button doneButton;

	// Faz 2 & 3 Tools tab action buttons
	private Button copyDiagnosticsButton;
	private int copyDiagBaseY;
	private Button troubleshootingButton;
	private int troubleBtnBaseY;
	private Button openWizardButton;
	private int wizardBtnBaseY;
	private Button benchmarkButton;
	private int benchBtnBaseY;
	private Button exportProfileButton;
	private int exportProfileBaseY;
	private Button importProfileButton;
	private int importProfileBaseY;

	// Faz 2 Wizard view controls
	private Button wizardApplyButton;
	private Button wizardAbButton;
	private Button wizardSkipButton;
	private final List<StyledLine> wizardLines = new ArrayList<>();
	private int wizardContentHeight;

	// Faz 2 Troubleshooting view controls
	private Button troubleCopyButton;
	private Button troubleBackButton;
	private final List<StyledLine> troubleLines = new ArrayList<>();
	private int troubleContentHeight;

	// Faz 3 Benchmark view controls
	private Button benchStartButton;
	private Button benchCopyButton;
	private Button benchBackButton;
	private final List<StyledLine> benchLines = new ArrayList<>();
	private int benchContentHeight;

	// Faz 3 Profile Import diff preview controls
	private Button importApplyButton;
	private Button importCancelButton;
	private PixelScaleProfileCodec.ParseResult pendingImport;
	private final List<StyledLine> importLines = new ArrayList<>();
	private int importContentHeight;

	private int scrollOffset;
	private int listBottom;
	private String lastPresetSummary;

	protected AbstractRegistryPixelScaleScreen(Screen parent) {
		super(Component.translatable("pixelscale.title"));
		this.parent = parent;
		ViewMode req = requestedInitialMode;
		requestedInitialMode = ViewMode.SETTINGS;
		this.viewMode = sanitizeViewMode(req);
		this.openedSubViewFromSettings = false;
	}

	private ViewMode sanitizeViewMode(ViewMode mode) {
		if (mode == ViewMode.WIZARD && !config.enableFirstRunWizard) {
			return ViewMode.SETTINGS;
		}
		if (mode == ViewMode.TROUBLESHOOTING && !config.enableTroubleshootingScreen) {
			return ViewMode.SETTINGS;
		}
		return (mode != null) ? mode : ViewMode.SETTINGS;
	}

	protected abstract void closeToParent();

	protected abstract void setWidgetVisible(AbstractWidget widget, boolean visible);

	protected abstract boolean isWidgetVisible(AbstractWidget widget);

	@Override
	protected void init() {
		tabButtons.clear();
		controlsByTab.clear();
		contentHeights.clear();
		wizardLines.clear();
		troubleLines.clear();
		benchLines.clear();
		importLines.clear();
		scrollOffset = 0;

		PixelScaleAutoResolver.resolve(config, PixelScaleAutoResolver.detectContext());
		allDefs = PixelScaleSettingRegistry.create(
			config,
			PixelScaleAutoResolver::detectContext,
			() -> {
				pendingRevert.keep();
				lastPresetSummary = PixelScaleEngine.get().applyRecommendedPreset();
				syncWidgetsFromConfig();
			}
		);

		int centerX = this.width / 2;
		int leftX = centerX - (CONTENT_W / 2);
		int rightX = leftX + HALF_W + COL_GAP;

		// 4 Tab header buttons
		SettingDef.Tab[] tabs = SettingDef.Tab.values();
		int tabGap = 4;
		int tabW = (CONTENT_W - tabGap * (tabs.length - 1)) / tabs.length;
		for (int i = 0; i < tabs.length; i++) {
			SettingDef.Tab tab = tabs[i];
			int tx = leftX + i * (tabW + tabGap);
			Button tb = Button.builder(Component.translatable(tab.translationKey), btn -> {
				if (activeTab != tab) {
					activeTab = tab;
					scrollOffset = 0;
					syncWidgetsFromConfig();
				}
			}).bounds(tx, TAB_Y, tabW, 20).build();
			this.addRenderableWidget(tb);
			tabButtons.put(tab, tb);
		}

		// Build all 25 registry controls + Profile selector once (zero rebuildWidgets!)
		for (SettingDef.Tab tab : tabs) {
			List<BoundControl> tabList = new ArrayList<>();
			controlsByTab.put(tab, tabList);
			List<SettingDef<?>> defs = PixelScaleSettingRegistry.entriesForTab(allDefs, tab);
			int y = LIST_TOP + 2;

			if (tab == SettingDef.Tab.BASIC) {
				profileBaseY = y;
				profileButton = Button.builder(Component.empty(), btn -> cycleProfile())
					.bounds(leftX, y, HALF_W, 20)
					.build();
				this.addRenderableWidget(profileButton);

				SettingDef<?> presetDef = PixelScaleSettingRegistry.findById(defs, "recommended_preset");
				if (presetDef != null) {
					BoundControl presetCtrl = createControl(presetDef, rightX, y, HALF_W);
					this.addRenderableWidget(presetCtrl.widget);
					tabList.add(presetCtrl);
				}
				y += ROW_H;
			}

			int col = 0;
			for (SettingDef<?> def : defs) {
				if (tab == SettingDef.Tab.BASIC && "recommended_preset".equals(def.id())) {
					continue;
				}
				boolean fullWidth = isFullWidthControl(def);
				if (fullWidth && col == 1) {
					y += ROW_H;
					col = 0;
				}
				int x = fullWidth ? leftX : (col == 0 ? leftX : rightX);
				int w = fullWidth ? CONTENT_W : HALF_W;
				BoundControl ctrl = createControl(def, x, y, w);
				this.addRenderableWidget(ctrl.widget);
				tabList.add(ctrl);
				if (fullWidth) {
					y += ROW_H;
					col = 0;
				} else if (col == 0) {
					col = 1;
				} else {
					y += ROW_H;
					col = 0;
				}
			}
			if (col == 1) {
				y += ROW_H;
			}

			if (tab == SettingDef.Tab.TOOLS) {
				y += 4;
				copyDiagBaseY = y;
				troubleBtnBaseY = y;
				copyDiagnosticsButton = Button.builder(
					Component.translatable("pixelscale.tools.copy_diagnostics").withStyle(ChatFormatting.AQUA),
					btn -> copyDiagnosticsToClipboard()
				).bounds(leftX, y, HALF_W, 20).build();
				copyDiagnosticsButton.setTooltip(Tooltip.create(Component.translatable("pixelscale.tools.copy_diagnostics.tooltip")));
				this.addRenderableWidget(copyDiagnosticsButton);

				troubleshootingButton = Button.builder(
					Component.translatable("pixelscale.tools.troubleshooting").withStyle(ChatFormatting.GOLD),
					btn -> openSubViewFromSettings(ViewMode.TROUBLESHOOTING)
				).bounds(rightX, y, HALF_W, 20).build();
				troubleshootingButton.setTooltip(Tooltip.create(Component.translatable("pixelscale.tools.troubleshooting.tooltip")));
				this.addRenderableWidget(troubleshootingButton);

				if (config.enableDiagnosticTools || config.enableTroubleshootingScreen) {
					y += ROW_H;
				}

				wizardBtnBaseY = y;
				openWizardButton = Button.builder(
					Component.translatable("pixelscale.tools.open_wizard").withStyle(ChatFormatting.GREEN),
					btn -> openSubViewFromSettings(ViewMode.WIZARD)
				).bounds(leftX, y, CONTENT_W, 20).build();
				openWizardButton.setTooltip(Tooltip.create(Component.translatable("pixelscale.tools.open_wizard.tooltip")));
				this.addRenderableWidget(openWizardButton);

				if (config.enableFirstRunWizard) {
					y += ROW_H;
				}

				// Faz 3 tools: 20s Benchmark + Profile JSON Export / Import
				benchBtnBaseY = y;
				exportProfileBaseY = y;
				benchmarkButton = Button.builder(
					Component.translatable("pixelscale.tools.benchmark").withStyle(ChatFormatting.GOLD),
					btn -> openSubViewFromSettings(ViewMode.BENCHMARK)
				).bounds(leftX, y, HALF_W, 20).build();
				benchmarkButton.setTooltip(Tooltip.create(Component.translatable("pixelscale.tools.benchmark.tooltip")));
				this.addRenderableWidget(benchmarkButton);

				exportProfileButton = Button.builder(
					Component.translatable("pixelscale.tools.export_profile").withStyle(ChatFormatting.AQUA),
					btn -> exportProfileToClipboard()
				).bounds(rightX, y, HALF_W, 20).build();
				exportProfileButton.setTooltip(Tooltip.create(Component.translatable("pixelscale.tools.export_profile.tooltip")));
				this.addRenderableWidget(exportProfileButton);
				y += ROW_H;

				importProfileBaseY = y;
				importProfileButton = Button.builder(
					Component.translatable("pixelscale.tools.import_profile").withStyle(ChatFormatting.YELLOW),
					btn -> openProfileImportPreview()
				).bounds(leftX, y, CONTENT_W, 20).build();
				importProfileButton.setTooltip(Tooltip.create(Component.translatable("pixelscale.tools.import_profile.tooltip")));
				this.addRenderableWidget(importProfileButton);
				y += ROW_H;
			}

			contentHeights.put(tab, Math.max(0, y - LIST_TOP));
		}

		// Keep / Revert confirmation controls (visible only when a risky change is pending)
		int barY = this.height - 54;
		keepButton = Button.builder(
			Component.translatable("pixelscale.revert.keep").withStyle(ChatFormatting.GREEN),
			btn -> {
				pendingRevert.keep();
				config.save();
				syncWidgetsFromConfig();
			}
		).bounds(leftX + CONTENT_W - 118, barY + 2, 56, 18).build();
		this.addRenderableWidget(keepButton);

		revertButton = Button.builder(
			Component.translatable("pixelscale.revert.undo").withStyle(ChatFormatting.RED),
			btn -> revertPendingNow()
		).bounds(leftX + CONTENT_W - 58, barY + 2, 56, 18).build();
		this.addRenderableWidget(revertButton);

		// Faz 2 Regression Guard 1-click disable banner buttons
		guardDisableButton = Button.builder(
			Component.translatable("pixelscale.guard.disable_fg").withStyle(ChatFormatting.RED),
			btn -> {
				config.frameGenMode = PixelScaleConfig.FrameGenMode.OFF;
				config.activeProfile = PixelScaleConfig.Profile.CUSTOM;
				config.save();
				PixelScaleEngine.get().invalidateHistory();
				PixelScaleRegressionGuard.get().dismissAlert();
				syncWidgetsFromConfig();
			}
		).bounds(leftX + CONTENT_W - 122, barY + 2, 66, 18).build();
		this.addRenderableWidget(guardDisableButton);

		guardKeepButton = Button.builder(
			Component.translatable("pixelscale.guard.keep_fg").withStyle(ChatFormatting.GRAY),
			btn -> {
				PixelScaleRegressionGuard.get().dismissAlert();
				syncWidgetsFromConfig();
			}
		).bounds(leftX + CONTENT_W - 52, barY + 2, 50, 18).build();
		this.addRenderableWidget(guardKeepButton);

		doneButton = Button.builder(Component.translatable("pixelscale.done"), btn -> saveAndClose())
			.bounds(centerX - 100, this.height - 26, 200, 20)
			.build();
		this.addRenderableWidget(doneButton);

		// Faz 2 Wizard view controls
		int subBtnY = this.height - 28;
		int triW = 102;
		int triGap = 5;
		wizardApplyButton = Button.builder(
			Component.translatable("pixelscale.wizard.apply").withStyle(ChatFormatting.GREEN),
			btn -> {
				if (!PixelScaleWizardController.get().canApplyRecommended()) {
					return;
				}
				lastPresetSummary = PixelScaleEngine.get().applyRecommendedPreset();
				config.firstRunWizardCompleted = true;
				config.save();
				if (openedSubViewFromSettings) {
					switchViewMode(ViewMode.SETTINGS);
				} else {
					closeToParent();
				}
			}
		).bounds(leftX, subBtnY, triW, 20).build();
		this.addRenderableWidget(wizardApplyButton);

		wizardAbButton = Button.builder(
			Component.translatable("pixelscale.wizard.start_ab").withStyle(ChatFormatting.AQUA),
			btn -> {
				if (config.enableFirstRunWizard && this.minecraft != null && this.minecraft.level != null) {
					PixelScaleWizardController.get().startAbTest(config, System.currentTimeMillis());
					closeToWorld();
				}
			}
		).bounds(leftX + triW + triGap, subBtnY, triW, 20).build();
		this.addRenderableWidget(wizardAbButton);

		wizardSkipButton = Button.builder(
			Component.translatable("pixelscale.wizard.skip").withStyle(ChatFormatting.GRAY),
			btn -> {
				config.firstRunWizardCompleted = true;
				config.save();
				if (openedSubViewFromSettings) {
					switchViewMode(ViewMode.SETTINGS);
				} else {
					closeToParent();
				}
			}
		).bounds(leftX + (triW + triGap) * 2, subBtnY, triW, 20).build();
		this.addRenderableWidget(wizardSkipButton);

		// Faz 2 Troubleshooting view controls
		int trBtnY = this.height - 26;
		troubleCopyButton = Button.builder(
			Component.translatable("pixelscale.tools.copy_diagnostics").withStyle(ChatFormatting.AQUA),
			btn -> copyDiagnosticsToClipboard()
		).bounds(leftX, trBtnY, HALF_W, 20).build();
		this.addRenderableWidget(troubleCopyButton);

		int backX = config.enableDiagnosticTools ? rightX : (centerX - HALF_W / 2);
		troubleBackButton = Button.builder(
			Component.translatable("pixelscale.back"),
			btn -> exitSubView()
		).bounds(backX, trBtnY, HALF_W, 20).build();
		this.addRenderableWidget(troubleBackButton);

		// Faz 3 Benchmark view controls
		benchStartButton = Button.builder(
			Component.translatable("pixelscale.bench.start").withStyle(ChatFormatting.GREEN),
			btn -> {
				if (this.minecraft != null && this.minecraft.level != null) {
					PixelScaleBenchmarkController.get().start(config, System.currentTimeMillis());
					closeToWorld();
				}
			}
		).bounds(leftX, subBtnY, triW, 20).build();
		this.addRenderableWidget(benchStartButton);

		benchCopyButton = Button.builder(
			Component.translatable("pixelscale.bench.copy").withStyle(ChatFormatting.AQUA),
			btn -> copyBenchmarkToClipboard()
		).bounds(leftX + triW + triGap, subBtnY, triW, 20).build();
		this.addRenderableWidget(benchCopyButton);

		benchBackButton = Button.builder(
			Component.translatable("pixelscale.back").withStyle(ChatFormatting.GRAY),
			btn -> exitSubView()
		).bounds(leftX + (triW + triGap) * 2, subBtnY, triW, 20).build();
		this.addRenderableWidget(benchBackButton);

		// Faz 3 Profile Import diff preview controls
		importApplyButton = Button.builder(
			Component.translatable("pixelscale.profile_io.apply").withStyle(ChatFormatting.GREEN),
			btn -> applyPendingImport()
		).bounds(leftX, trBtnY, HALF_W, 20).build();
		this.addRenderableWidget(importApplyButton);

		importCancelButton = Button.builder(
			Component.translatable("pixelscale.profile_io.cancel").withStyle(ChatFormatting.GRAY),
			btn -> {
				pendingImport = null;
				exitSubView();
			}
		).bounds(rightX, trBtnY, HALF_W, 20).build();
		this.addRenderableWidget(importCancelButton);

		rebuildWizardLines();
		rebuildTroubleshootingLines();
		rebuildBenchmarkLines();
		rebuildImportLines();
		syncWidgetsFromConfig();
	}

	private void closeToWorld() {
		this.parent = null;
		closeToParent();
	}

	private void exitSubView() {
		if (openedSubViewFromSettings) {
			switchViewMode(ViewMode.SETTINGS);
		} else {
			closeToParent();
		}
	}

	private void openSubViewFromSettings(ViewMode target) {
		ViewMode safe = sanitizeViewMode(target);
		if (safe == ViewMode.SETTINGS) {
			return;
		}
		openedSubViewFromSettings = true;
		if (safe == ViewMode.WIZARD) {
			rebuildWizardLines();
		} else if (safe == ViewMode.TROUBLESHOOTING) {
			rebuildTroubleshootingLines();
		} else if (safe == ViewMode.BENCHMARK) {
			rebuildBenchmarkLines();
		} else if (safe == ViewMode.PROFILE_IMPORT) {
			rebuildImportLines();
		}
		switchViewMode(safe);
	}

	private void switchViewMode(ViewMode next) {
		viewMode = sanitizeViewMode(next);
		scrollOffset = 0;
		syncWidgetsFromConfig();
	}

	private void copyDiagnosticsToClipboard() {
		if (!config.enableDiagnosticTools) {
			lastPresetSummary = Component.translatable("pixelscale.tools.diagnostics_disabled").getString();
			return;
		}
		String report = PixelScaleDiagnostics.buildLiveReport();
		if (this.minecraft != null && this.minecraft.keyboardHandler != null) {
			this.minecraft.keyboardHandler.setClipboard(report);
		}
		lastPresetSummary = Component.translatable("pixelscale.tools.diagnostics_copied").getString();
	}

	private void copyBenchmarkToClipboard() {
		PixelScaleBenchmarkController.BenchmarkResult res = PixelScaleBenchmarkController.get().getLastResult();
		if (res == null) {
			return;
		}
		String report = PixelScaleBenchmarkController.formatClipboardReport(res, System.getProperty("user.name", ""));
		if (this.minecraft != null && this.minecraft.keyboardHandler != null) {
			this.minecraft.keyboardHandler.setClipboard(report);
		}
		lastPresetSummary = Component.translatable("pixelscale.bench.copied").getString();
	}

	private void exportProfileToClipboard() {
		String json = PixelScaleProfileCodec.exportJson(config);
		if (this.minecraft != null && this.minecraft.keyboardHandler != null) {
			this.minecraft.keyboardHandler.setClipboard(json);
		}
		lastPresetSummary = Component.translatable("pixelscale.profile_io.exported").getString();
	}

	private void openProfileImportPreview() {
		String raw = (this.minecraft != null && this.minecraft.keyboardHandler != null)
			? this.minecraft.keyboardHandler.getClipboard()
			: "";
		pendingImport = PixelScaleProfileCodec.previewImport(raw, config);
		openSubViewFromSettings(ViewMode.PROFILE_IMPORT);
	}

	private void applyPendingImport() {
		if (pendingImport == null || !pendingImport.valid() || pendingImport.diffs().isEmpty()) {
			return;
		}
		int applied = PixelScaleProfileCodec.applyImport(pendingImport, config, PixelScaleAutoResolver.detectContext());
		config.save();
		PixelScaleEngine.get().invalidateHistory();
		lastPresetSummary = Component.translatable("pixelscale.profile_io.applied", applied).getString();
		pendingImport = null;
		switchViewMode(ViewMode.SETTINGS);
	}

	private void rebuildWizardLines() {
		wizardLines.clear();
		int wrapW = CONTENT_W - 18;
		PixelScaleEngine engine = PixelScaleEngine.get();
		String[] gpu = PixelScaleDiagnostics.detectGpuAndDriver(engine);
		String backend = engine.getGraphicsBackendName();
		boolean shaders = engine.isIrisShaderActiveCached() || IrisCompatBridge.isShaderPackInUse();
		String shaderState = Component.translatable(shaders ? "pixelscale.state.on" : "pixelscale.state.off").getString();

		wizardLines.add(new StyledLine(Component.translatable("pixelscale.wizard.hardware_header").getString(), 0xFF7CF7D4, true));
		addWrappedLines(wizardLines, Component.translatable("pixelscale.wizard.gpu_line", gpu[0]).getString(), wrapW, 0xFFE6EDF3);
		addWrappedLines(wizardLines, Component.translatable("pixelscale.wizard.backend_line", backend, shaderState).getString(), wrapW, 0xFFB8C7D9);
		wizardLines.add(StyledLine.SPACER);

		PixelScaleWizardController.AbResult res = PixelScaleWizardController.get().getLastResult();
		if (res != null) {
			String recPreview = PixelScaleWizardController.previewRecommendedSummary();
			wizardLines.add(new StyledLine(Component.translatable("pixelscale.wizard.recommended_header").getString(), 0xFFFFD86B, true));
			addWrappedLines(wizardLines, recPreview, wrapW, 0xFFFFFFFF);
			wizardLines.add(StyledLine.SPACER);

			String key = (res.verdict() == PixelScaleWizardController.AbVerdict.BENEFIT)
				? "pixelscale.wizard.ab_benefit"
				: "pixelscale.wizard.ab_no_benefit";
			int color = (res.verdict() == PixelScaleWizardController.AbVerdict.BENEFIT) ? 0xFF4FD8B0 : 0xFFFFC145;
			String verdictText = Component.translatable(
				key,
				Math.round(res.offAvgFps()),
				Math.round(res.onAvgFps()),
				Math.round(res.gainPercent())
			).getString();
			addWrappedLines(wizardLines, verdictText, wrapW, color);
			addWrappedLines(wizardLines, Component.translatable("pixelscale.wizard.ab_restored").getString(), wrapW, 0xFFB8C7D9);
		} else {
			addWrappedLines(wizardLines, Component.translatable("pixelscale.wizard.pre_test_note").getString(), wrapW, 0xFFFFD86B);
			wizardLines.add(StyledLine.SPACER);
			addWrappedLines(wizardLines, Component.translatable("pixelscale.wizard.ab_note").getString(), wrapW, 0xFFB8C7D9);
		}

		wizardContentHeight = wizardLines.size() * LINE_H + 10;
	}

	private void rebuildTroubleshootingLines() {
		troubleLines.clear();
		int wrapW = CONTENT_W - 18;

		troubleLines.add(new StyledLine(Component.translatable("pixelscale.trouble.mod_warnings_header").getString(), 0xFFFFD86B, true));
		List<PixelScaleKnownIssues.ModWarning> warnings = PixelScaleKnownIssues.findActiveModWarnings();
		if (warnings.isEmpty()) {
			addWrappedLines(troubleLines, Component.translatable("pixelscale.trouble.no_mod_warnings").getString(), wrapW, 0xFF4FD8B0);
		} else {
			for (PixelScaleKnownIssues.ModWarning w : warnings) {
				addWrappedLines(troubleLines, "[" + w.modId() + "] " + w.title(), wrapW, 0xFFE85D5D);
				if (!w.summary().isEmpty()) {
					addWrappedLines(troubleLines, w.summary(), wrapW, 0xFFE6EDF3);
				}
				if (!w.workaround().isEmpty()) {
					addWrappedLines(troubleLines, w.workaround(), wrapW, 0xFFFFC145);
				}
				troubleLines.add(StyledLine.SPACER);
			}
		}
		troubleLines.add(StyledLine.SPACER);

		troubleLines.add(new StyledLine(Component.translatable("pixelscale.trouble.notes_header").getString(), 0xFF7CF7D4, true));
		addTroubleEntry(wrapW, "pixelscale.trouble.no_fkeys.title", "pixelscale.trouble.no_fkeys.body", 0xFF7CF7D4);
		addTroubleEntry(wrapW, "pixelscale.trouble.low_latency.title", "pixelscale.trouble.low_latency.body", 0xFFFFC145);
		addTroubleEntry(wrapW, "pixelscale.trouble.mjlauncher.title", "pixelscale.trouble.mjlauncher.body", 0xFFFFC145);
		addTroubleEntry(wrapW, "pixelscale.trouble.amd_dxgi.title", "pixelscale.trouble.amd_dxgi.body", 0xFFFFC145);
		addTroubleEntry(wrapW, "pixelscale.trouble.vulkan_mip.title", "pixelscale.trouble.vulkan_mip.body", 0xFFE6EDF3);
		addTroubleEntry(wrapW, "pixelscale.trouble.iris_jitter.title", "pixelscale.trouble.iris_jitter.body", 0xFFE6EDF3);
		addTroubleEntry(wrapW, "pixelscale.trouble.base_fps.title", "pixelscale.trouble.base_fps.body", 0xFFE6EDF3);

		troubleContentHeight = troubleLines.size() * LINE_H + 10;
	}

	private void rebuildBenchmarkLines() {
		benchLines.clear();
		int wrapW = CONTENT_W - 18;

		benchLines.add(new StyledLine(Component.translatable("pixelscale.bench.overview_header").getString(), 0xFF7CF7D4, true));
		addWrappedLines(benchLines, Component.translatable("pixelscale.bench.overview_body").getString(), wrapW, 0xFFB8C7D9);
		benchLines.add(StyledLine.SPACER);

		benchLines.add(new StyledLine(Component.translatable("pixelscale.bench.results_header").getString(), 0xFFFFD86B, true));
		PixelScaleBenchmarkController.BenchmarkResult res = PixelScaleBenchmarkController.get().getLastResult();
		if (res == null) {
			addWrappedLines(benchLines, Component.translatable("pixelscale.bench.no_results").getString(), wrapW, 0xFFB8C7D9);
		} else {
			String irisStr = Component.translatable(res.irisShadersActive() ? "pixelscale.state.on" : "pixelscale.state.off").getString();
			addWrappedLines(benchLines, Component.translatable("pixelscale.bench.scene_fixed").getString(), wrapW, 0xFF7CF7D4);
			addWrappedLines(benchLines, Component.translatable("pixelscale.bench.mode_line", res.modeLabel(), res.backendName(), irisStr).getString(), wrapW, 0xFFE6EDF3);
			addWrappedLines(benchLines, Component.translatable(
				"pixelscale.bench.off_line",
				String.format(Locale.ROOT, "%.1f", res.offStats().avgFps()),
				String.format(Locale.ROOT, "%.1f", res.offStats().onePercentLowFps()),
				String.format(Locale.ROOT, "%.2f", res.offStats().avgFrameMs())
			).getString(), wrapW, 0xFFE6EDF3);
			addWrappedLines(benchLines, Component.translatable(
				"pixelscale.bench.on_line",
				String.format(Locale.ROOT, "%.1f", res.onStats().avgFps()),
				String.format(Locale.ROOT, "%.1f", res.onStats().onePercentLowFps()),
				String.format(Locale.ROOT, "%.2f", res.onStats().avgFrameMs())
			).getString(), wrapW, 0xFF4FD8B0);
			int deltaColor = res.avgGainPercent() >= 0.0f ? 0xFF4FD8B0 : 0xFFE85D5D;
			addWrappedLines(benchLines, Component.translatable(
				"pixelscale.bench.delta_line",
				String.format(Locale.ROOT, "%+.1f", res.avgGainPercent()),
				String.format(Locale.ROOT, "%+.1f", res.lowGainPercent())
			).getString(), wrapW, deltaColor);
		}

		benchContentHeight = benchLines.size() * LINE_H + 10;
	}

	private void rebuildImportLines() {
		importLines.clear();
		int wrapW = CONTENT_W - 18;
		if (pendingImport == null) {
			importContentHeight = 10;
			return;
		}
		if (!pendingImport.valid()) {
			importLines.add(new StyledLine(Component.translatable("pixelscale.profile_io.error_header").getString(), 0xFFE85D5D, true));
			String err = Component.translatable(pendingImport.errorKey(), pendingImport.schemaVersion()).getString();
			addWrappedLines(importLines, err, wrapW, 0xFFFFC145);
			importContentHeight = importLines.size() * LINE_H + 10;
			return;
		}

		importLines.add(new StyledLine(
			Component.translatable("pixelscale.profile_io.diff_header", pendingImport.diffs().size()).getString(),
			0xFF7CF7D4, true
		));
		if (pendingImport.diffs().isEmpty()) {
			addWrappedLines(importLines, Component.translatable("pixelscale.profile_io.no_changes").getString(), wrapW, 0xFF4FD8B0);
		} else {
			for (PixelScaleProfileCodec.DiffEntry d : pendingImport.diffs()) {
				String line = "• " + d.key() + ": " + d.currentValue() + " -> " + d.incomingValue();
				addWrappedLines(importLines, line, wrapW, 0xFFE6EDF3);
			}
		}

		if (!pendingImport.ignoredKeys().isEmpty()) {
			importLines.add(StyledLine.SPACER);
			addWrappedLines(importLines, Component.translatable(
				"pixelscale.profile_io.ignored_keys",
				pendingImport.ignoredKeys().size(),
				String.join(", ", pendingImport.ignoredKeys())
			).getString(), wrapW, 0xFFB8C7D9);
		}
		if (!pendingImport.rejectedEntries().isEmpty()) {
			importLines.add(StyledLine.SPACER);
			addWrappedLines(importLines, Component.translatable(
				"pixelscale.profile_io.rejected_keys",
				pendingImport.rejectedEntries().size(),
				String.join(", ", pendingImport.rejectedEntries())
			).getString(), wrapW, 0xFFFFC145);
		}

		importContentHeight = importLines.size() * LINE_H + 10;
	}

	private void addTroubleEntry(int wrapW, String titleKey, String bodyKey, int titleColor) {
		addWrappedLines(troubleLines, "• " + Component.translatable(titleKey).getString(), wrapW, titleColor);
		addWrappedLines(troubleLines, Component.translatable(bodyKey).getString(), wrapW, 0xFFB8C7D9);
		troubleLines.add(StyledLine.SPACER);
	}

	private void addWrappedLines(List<StyledLine> dest, String text, int maxWidth, int color) {
		if (text == null || text.isEmpty() || this.font == null) {
			return;
		}
		String[] words = text.split(" ");
		StringBuilder current = new StringBuilder();
		for (String word : words) {
			if (current.length() == 0) {
				current.append(word);
			} else if (this.font.width(current + " " + word) <= maxWidth) {
				current.append(' ').append(word);
			} else {
				dest.add(new StyledLine(current.toString(), color, false));
				current.setLength(0);
				current.append(word);
			}
		}
		if (current.length() > 0) {
			dest.add(new StyledLine(current.toString(), color, false));
		}
	}

	private static boolean isFullWidthControl(SettingDef<?> def) {
		return def.kind() == SettingDef.Kind.ENUM || "enabled".equals(def.id());
	}

	private void cycleProfile() {
		PixelScaleConfig.Profile[] values = PixelScaleConfig.Profile.values();
		PixelScaleConfig.Profile next = values[(config.activeProfile.ordinal() + 1) % values.length];
		if (next == PixelScaleConfig.Profile.CUSTOM) {
			next = values[(next.ordinal() + 1) % values.length];
		}
		pendingRevert.keep();
		if (next == PixelScaleConfig.Profile.AUTO) {
			lastPresetSummary = PixelScaleEngine.get().applyRecommendedPreset();
		} else {
			lastPresetSummary = null;
			PixelScaleAutoResolver.applyProfile(config, next, PixelScaleAutoResolver.detectContext());
			config.save();
			PixelScaleEngine.get().invalidateHistory();
		}
		syncWidgetsFromConfig();
	}

	@SuppressWarnings("unchecked")
	private BoundControl createControl(SettingDef<?> rawDef, int x, int baseY, int w) {
		return switch (rawDef.kind()) {
			case ACTION -> {
				SettingDef<String> def = (SettingDef<String>) rawDef;
				Button btn = Button.builder(
					Component.translatable(def.labelKey()).withStyle(ChatFormatting.GOLD),
					b -> def.setter().accept("")
				).bounds(x, baseY, w, 20).build();
				yield new BoundControl(def, btn, baseY, () -> {});
			}
			case BOOL -> {
				SettingDef<Boolean> def = (SettingDef<Boolean>) rawDef;
				Button btn = Button.builder(Component.empty(), b -> {
					lastPresetSummary = null;
					boolean next = !Boolean.TRUE.equals(def.getter().get());
					onSettingChanged(def, () -> def.setter().accept(next));
				}).bounds(x, baseY, w, 20).build();
				yield new BoundControl(def, btn, baseY, () -> {
					boolean on = Boolean.TRUE.equals(def.getter().get());
					Component stateText = Component.translatable(on ? "pixelscale.state.on" : "pixelscale.state.off")
						.withStyle(on ? ChatFormatting.GREEN : ChatFormatting.RED);
					btn.setMessage(Component.translatable("pixelscale.format.option_value",
						Component.translatable(def.labelKey()), stateText));
				});
			}
			case TRI -> {
				SettingDef<PixelScaleConfig.Tri> def = (SettingDef<PixelScaleConfig.Tri>) rawDef;
				Button btn = Button.builder(Component.empty(), b -> {
					lastPresetSummary = null;
					PixelScaleConfig.Tri cur = def.getter().get();
					PixelScaleConfig.Tri[] vals = PixelScaleConfig.Tri.values();
					PixelScaleConfig.Tri next = vals[(cur.ordinal() + 1) % vals.length];
					onSettingChanged(def, () -> def.setter().accept(next));
				}).bounds(x, baseY, w, 20).build();
				yield new BoundControl(def, btn, baseY, () -> {
					PixelScaleConfig.Tri cur = def.getter().get();
					Component valComp;
					if (cur == PixelScaleConfig.Tri.AUTO) {
						boolean resolved = PixelScaleSettingRegistry.getResolvedTriBoolean(config, def.id());
						Component eff = Component.translatable(resolved ? "pixelscale.state.on" : "pixelscale.state.off");
						valComp = Component.translatable("pixelscale.tri.auto_resolved", eff)
							.withStyle(ChatFormatting.AQUA);
					} else {
						valComp = Component.translatable(cur.translationKey)
							.withStyle(cur == PixelScaleConfig.Tri.ON ? ChatFormatting.GREEN : ChatFormatting.RED);
					}
					btn.setMessage(Component.translatable("pixelscale.format.option_value",
						Component.translatable(def.labelKey()), valComp));
				});
			}
			case ENUM -> {
				SettingDef<Enum<?>> def = (SettingDef<Enum<?>>) rawDef;
				Enum<?>[] constants = (Enum<?>[]) def.valueType().getEnumConstants();
				Button btn = Button.builder(Component.empty(), b -> {
					lastPresetSummary = null;
					Enum<?> cur = def.getter().get();
					int idx = (cur != null) ? ((cur.ordinal() + 1) % constants.length) : 0;
					Enum<?> next = constants[idx];
					onSettingChanged(def, () -> def.setter().accept(next));
				}).bounds(x, baseY, w, 20).build();
				yield new BoundControl(def, btn, baseY, () -> {
					Enum<?> cur = def.getter().get();
					Component valComp = Component.translatable(PixelScaleSettingRegistry.enumTranslationKey(cur))
						.withStyle(ChatFormatting.YELLOW);
					btn.setMessage(Component.translatable("pixelscale.format.option_value",
						Component.translatable(def.labelKey()), valComp));
				});
			}
			case PERCENT -> {
				SettingDef<Float> def = (SettingDef<Float>) rawDef;
				float init = def.getter().get() != null ? def.getter().get() : def.min();
				RegistryPercentSlider slider = new RegistryPercentSlider(
					x, baseY, w, 20,
					Component.translatable(def.labelKey()),
					def.min(), def.max(), init,
					v -> {
						lastPresetSummary = null;
						onSettingChanged(def, () -> def.setter().accept(v));
					}
				);
				yield new BoundControl(def, slider, baseY, () -> {
					Float cur = def.getter().get();
					if (cur != null) {
						slider.setSliderValue(cur);
					}
				});
			}
			case INT -> {
				SettingDef<Integer> def = (SettingDef<Integer>) rawDef;
				int init = def.getter().get() != null ? def.getter().get() : (int) def.min();
				RegistryIntSlider slider = new RegistryIntSlider(
					x, baseY, w, 20,
					Component.translatable(def.labelKey()),
					(int) def.min(), (int) def.max(), init,
					v -> {
						lastPresetSummary = null;
						onSettingChanged(def, () -> def.setter().accept(v));
					}
				);
				yield new BoundControl(def, slider, baseY, () -> {
					Integer cur = def.getter().get();
					if (cur != null) {
						slider.setSliderValue(cur);
					}
				});
			}
		};
	}

	private void onSettingChanged(SettingDef<?> def, Runnable applyMutation) {
		if (def.riskyChange()) {
			pendingRevert.captureBeforeRiskyChange(config, System.currentTimeMillis());
		}
		applyMutation.run();
		if (def.invalidatesHistory()) {
			PixelScaleEngine.get().invalidateHistory();
		}
		syncWidgetsFromConfig();
	}

	private void revertPendingNow() {
		if (pendingRevert.revert(config)) {
			PixelScaleAutoResolver.resolve(config, PixelScaleAutoResolver.detectContext());
			PixelScaleEngine.get().invalidateHistory();
			config.save();
			syncWidgetsFromConfig();
		}
	}

	private boolean isGuardBannerVisible() {
		return viewMode == ViewMode.SETTINGS
			&& !pendingRevert.isPending()
			&& config.enableRegressionGuard
			&& PixelScaleRegressionGuard.get().isAlertBannerActive();
	}

	protected void syncWidgetsFromConfig() {
		boolean settingsMode = (viewMode == ViewMode.SETTINGS);
		boolean wizardMode = (viewMode == ViewMode.WIZARD);
		boolean troubleMode = (viewMode == ViewMode.TROUBLESHOOTING);
		boolean benchMode = (viewMode == ViewMode.BENCHMARK);
		boolean importMode = (viewMode == ViewMode.PROFILE_IMPORT);
		boolean pending = settingsMode && pendingRevert.isPending();
		boolean guardBanner = isGuardBannerVisible();

		listBottom = (pending || guardBanner) ? (this.height - 58) : (this.height - 32);
		int maxScr = maxScroll();
		if (scrollOffset > maxScr) {
			scrollOffset = maxScr;
		}
		if (scrollOffset < 0) {
			scrollOffset = 0;
		}

		// Tab buttons
		for (Map.Entry<SettingDef.Tab, Button> entry : tabButtons.entrySet()) {
			Button tb = entry.getValue();
			setWidgetVisible(tb, settingsMode);
			tb.active = settingsMode;
			boolean selected = (entry.getKey() == activeTab);
			Component label = Component.translatable(entry.getKey().translationKey)
				.withStyle(selected ? ChatFormatting.AQUA : ChatFormatting.GRAY);
			tb.setMessage(label);
		}

		// Profile selector (BASIC tab row 0)
		if (profileButton != null) {
			int py = profileBaseY - scrollOffset;
			profileButton.setY(py);
			boolean visible = settingsMode && (activeTab == SettingDef.Tab.BASIC) && py >= LIST_TOP && (py + 20) <= listBottom;
			setWidgetVisible(profileButton, visible);
			profileButton.active = visible;
			Component profVal = Component.translatable(config.activeProfile.translationKey)
				.withStyle(config.activeProfile == PixelScaleConfig.Profile.CUSTOM ? ChatFormatting.GRAY : ChatFormatting.AQUA);
			profileButton.setMessage(Component.translatable("pixelscale.format.option_value",
				Component.translatable("pixelscale.option.profile"), profVal));
			profileButton.setTooltip(Tooltip.create(Component.translatable("pixelscale.tooltip.profile")));
		}

		// All 25 registry controls
		for (Map.Entry<SettingDef.Tab, List<BoundControl>> entry : controlsByTab.entrySet()) {
			boolean tabMatch = settingsMode && (entry.getKey() == activeTab);
			for (BoundControl ctrl : entry.getValue()) {
				int wy = ctrl.baseY - scrollOffset;
				ctrl.widget.setY(wy);
				boolean inBounds = tabMatch && ctrl.def.visible().getAsBoolean()
					&& wy >= LIST_TOP && (wy + 20) <= listBottom;
				setWidgetVisible(ctrl.widget, inBounds);
				String inactiveReason = ctrl.def.getInactiveReasonKey();
				ctrl.widget.active = inBounds && (inactiveReason == null);
				ctrl.syncValue.run();
				ctrl.widget.setTooltip(Tooltip.create(buildTooltipComponent(ctrl.def, inactiveReason)));
			}
		}

		// Faz 2 & 3 Tools tab action buttons
		boolean toolsTab = settingsMode && (activeTab == SettingDef.Tab.TOOLS);
		syncToolsActionButton(copyDiagnosticsButton, copyDiagBaseY, toolsTab && config.enableDiagnosticTools);
		syncToolsActionButton(troubleshootingButton, troubleBtnBaseY, toolsTab && config.enableTroubleshootingScreen);
		syncToolsActionButton(openWizardButton, wizardBtnBaseY, toolsTab && config.enableFirstRunWizard);
		syncToolsActionButton(benchmarkButton, benchBtnBaseY, toolsTab);
		syncToolsActionButton(exportProfileButton, exportProfileBaseY, toolsTab);
		syncToolsActionButton(importProfileButton, importProfileBaseY, toolsTab);

		// Keep / Revert controls
		setSimpleButton(keepButton, pending, pending);
		setSimpleButton(revertButton, pending, pending);

		// Regression Guard controls
		setSimpleButton(guardDisableButton, guardBanner, guardBanner);
		setSimpleButton(guardKeepButton, guardBanner, guardBanner);

		setSimpleButton(doneButton, settingsMode, settingsMode);
		if (doneButton != null) {
			doneButton.setMessage(pending
				? Component.translatable("pixelscale.done").withStyle(ChatFormatting.GREEN)
				: Component.translatable("pixelscale.done"));
		}

		// Wizard controls
		boolean inWorld = this.minecraft != null && this.minecraft.level != null;
		boolean canApplyWizard = PixelScaleWizardController.get().canApplyRecommended();
		setSimpleButton(wizardApplyButton, wizardMode, wizardMode && canApplyWizard);
		if (wizardApplyButton != null) {
			wizardApplyButton.setTooltip(canApplyWizard
				? null
				: Tooltip.create(Component.translatable("pixelscale.wizard.apply_requires_test")));
		}
		setSimpleButton(wizardAbButton, wizardMode, wizardMode && inWorld);
		setSimpleButton(wizardSkipButton, wizardMode, wizardMode);

		// Troubleshooting controls
		setSimpleButton(troubleCopyButton, troubleMode && config.enableDiagnosticTools, troubleMode && config.enableDiagnosticTools);
		setSimpleButton(troubleBackButton, troubleMode, troubleMode);

		// Benchmark controls
		boolean hasBenchResult = PixelScaleBenchmarkController.get().getLastResult() != null;
		setSimpleButton(benchStartButton, benchMode, benchMode && inWorld);
		setSimpleButton(benchCopyButton, benchMode, benchMode && hasBenchResult);
		setSimpleButton(benchBackButton, benchMode, benchMode);

		// Profile Import controls
		boolean canApplyImport = importMode && pendingImport != null && pendingImport.valid() && !pendingImport.diffs().isEmpty();
		setSimpleButton(importApplyButton, importMode, canApplyImport);
		setSimpleButton(importCancelButton, importMode, importMode);
	}

	private void setSimpleButton(Button btn, boolean visible, boolean active) {
		if (btn != null) {
			setWidgetVisible(btn, visible);
			btn.active = active;
		}
	}

	private void syncToolsActionButton(Button btn, int baseY, boolean enabledAndOnTab) {
		if (btn == null) {
			return;
		}
		int wy = baseY - scrollOffset;
		btn.setY(wy);
		boolean vis = enabledAndOnTab && wy >= LIST_TOP && (wy + 20) <= listBottom;
		setWidgetVisible(btn, vis);
		btn.active = vis;
	}

	private static Component buildTooltipComponent(SettingDef<?> def, String inactiveReasonKey) {
		MutableComponent tip = Component.translatable(def.tooltipKey()).copy();
		if (def.performanceImpact() != SettingDef.Impact.NONE || def.qualityImpact() != SettingDef.Impact.NONE) {
			tip.append(CommonComponents.NEW_LINE);
			tip.append(Component.translatable(
				"pixelscale.impact.badge",
				Component.translatable(def.performanceImpact().translationKey).withStyle(impactColor(def.performanceImpact())),
				Component.translatable(def.qualityImpact().translationKey).withStyle(impactColor(def.qualityImpact()))
			).withStyle(ChatFormatting.GRAY));
		}
		if (inactiveReasonKey != null) {
			tip.append(CommonComponents.NEW_LINE);
			tip.append(Component.translatable(
				"pixelscale.inactive.prefix",
				Component.translatable(inactiveReasonKey)
			).withStyle(ChatFormatting.RED));
		}
		return tip;
	}

	private static ChatFormatting impactColor(SettingDef.Impact impact) {
		return switch (impact) {
			case HIGH -> ChatFormatting.RED;
			case MEDIUM -> ChatFormatting.YELLOW;
			case LOW -> ChatFormatting.GREEN;
			case NONE -> ChatFormatting.DARK_GRAY;
		};
	}

	private static int impactBarArgb(SettingDef.Impact impact) {
		return switch (impact) {
			case HIGH -> 0xFFE85D5D;
			case MEDIUM -> 0xFFF2C94C;
			case LOW -> 0xFF4FD8B0;
			case NONE -> 0x00000000;
		};
	}

	private int maxScroll() {
		return switch (viewMode) {
			case WIZARD -> Math.max(0, wizardContentHeight - Math.max(1, (this.height - 36) - SUBVIEW_TOP));
			case TROUBLESHOOTING -> Math.max(0, troubleContentHeight - Math.max(1, (this.height - 34) - SUBVIEW_TOP));
			case BENCHMARK -> Math.max(0, benchContentHeight - Math.max(1, (this.height - 36) - SUBVIEW_TOP));
			case PROFILE_IMPORT -> Math.max(0, importContentHeight - Math.max(1, (this.height - 34) - SUBVIEW_TOP));
			case SETTINGS -> {
				int ch = contentHeights.getOrDefault(activeTab, 0);
				yield Math.max(0, ch - Math.max(1, listBottom - LIST_TOP));
			}
		};
	}

	protected final boolean handleScroll(double deltaY) {
		int max = maxScroll();
		if (max <= 0) {
			return false;
		}
		int next = Math.max(0, Math.min(max, scrollOffset - (int) Math.round(deltaY * 18.0)));
		if (next != scrollOffset) {
			scrollOffset = next;
			syncWidgetsFromConfig();
			return true;
		}
		return false;
	}

	protected final void renderChrome(ScreenDrawOps ops) {
		if (viewMode == ViewMode.WIZARD) {
			renderSubViewChrome(ops, Component.translatable("pixelscale.wizard.title"),
				Component.translatable("pixelscale.wizard.subtitle").getString(), 0xFF7CF7D4,
				wizardLines, wizardContentHeight, this.height - 36);
			return;
		}
		if (viewMode == ViewMode.TROUBLESHOOTING) {
			String sub = (lastPresetSummary != null && !lastPresetSummary.isEmpty())
				? lastPresetSummary
				: formatLocalizedScreenStatus();
			int subColor = (lastPresetSummary != null && !lastPresetSummary.isEmpty()) ? 0xFF4FD8B0 : 0xFF7CF7D4;
			renderSubViewChrome(ops, Component.translatable("pixelscale.trouble.title"),
				sub, subColor, troubleLines, troubleContentHeight, this.height - 34);
			return;
		}
		if (viewMode == ViewMode.BENCHMARK) {
			String sub = (lastPresetSummary != null && !lastPresetSummary.isEmpty())
				? lastPresetSummary
				: Component.translatable("pixelscale.bench.subtitle").getString();
			int subColor = (lastPresetSummary != null && !lastPresetSummary.isEmpty()) ? 0xFF4FD8B0 : 0xFF7CF7D4;
			renderSubViewChrome(ops, Component.translatable("pixelscale.bench.title"),
				sub, subColor, benchLines, benchContentHeight, this.height - 36);
			return;
		}
		if (viewMode == ViewMode.PROFILE_IMPORT) {
			renderSubViewChrome(ops, Component.translatable("pixelscale.profile_io.title"),
				Component.translatable("pixelscale.profile_io.subtitle").getString(), 0xFFFFD86B,
				importLines, importContentHeight, this.height - 34);
			return;
		}

		if (pendingRevert.isExpired(System.currentTimeMillis())) {
			revertPendingNow();
		}

		int centerX = this.width / 2;
		int leftX = centerX - (CONTENT_W / 2);

		// Title & live telemetry pill
		ops.drawCentered(this.font, this.title, centerX, 7, 0xFFFFFFFF);
		String status = (lastPresetSummary != null && !lastPresetSummary.isEmpty())
			? lastPresetSummary
			: formatLocalizedScreenStatus();
		int statusColor = (lastPresetSummary != null && !lastPresetSummary.isEmpty()) ? 0xFFFFD86B : 0xFF7CF7D4;
		int badgeW = Math.min(this.width - 16, this.font.width(status) + 14);
		int badgeX = centerX - badgeW / 2;
		ops.fill(badgeX, 19, badgeX + badgeW, 34, 0x99111922);
		ops.drawCentered(this.font, Component.literal(status), centerX, 23, statusColor);

		// Active tab underline accent
		Button activeBtn = tabButtons.get(activeTab);
		if (activeBtn != null) {
			ops.fill(activeBtn.getX(), activeBtn.getY() + activeBtn.getHeight() - 2,
				activeBtn.getX() + activeBtn.getWidth(), activeBtn.getY() + activeBtn.getHeight(), 0xFF4FD8B0);
		}
		ops.fill(leftX, LIST_TOP - 2, leftX + CONTENT_W, LIST_TOP - 1, 0x444FD8B0);

		// 2px color-coded performance impact indicator bar on visible settings
		List<BoundControl> activeControls = controlsByTab.get(activeTab);
		if (activeControls != null) {
			for (BoundControl ctrl : activeControls) {
				if (!isWidgetVisible(ctrl.widget)) {
					continue;
				}
				int barColor = impactBarArgb(ctrl.def.performanceImpact());
				if (barColor != 0) {
					int x = ctrl.widget.getX();
					int y = ctrl.widget.getY();
					ops.fill(x - 3, y + 2, x - 1, y + ctrl.widget.getHeight() - 2, barColor);
				}
			}
		}

		// Scrollbar when needed on tiny windows
		int max = maxScroll();
		if (max > 0) {
			int trackX = leftX + CONTENT_W + 4;
			int trackH = Math.max(20, listBottom - LIST_TOP);
			int ch = contentHeights.getOrDefault(activeTab, trackH);
			int thumbH = Math.max(16, (int) ((float) trackH * trackH / Math.max(trackH + 1, ch)));
			int thumbY = LIST_TOP + (int) ((float) scrollOffset / max * (trackH - thumbH));
			ops.fill(trackX, LIST_TOP, trackX + 3, listBottom, 0x55000000);
			ops.fill(trackX, thumbY, trackX + 3, thumbY + thumbH, 0xCC4FD8B0);
		}

		// 10-second Keep / Revert warning banner (fill stops before buttons so Keep/Revert stay unobscured)
		if (pendingRevert.isPending()) {
			int barY = this.height - 54;
			int textEndX = leftX + CONTENT_W - 122;
			ops.fill(leftX, barY, textEndX, barY + 22, 0xCC2A1E0A);
			ops.fill(leftX, barY, leftX + CONTENT_W, barY + 1, 0xFFFFC145);
			ops.fill(leftX, barY + 21, leftX + CONTENT_W, barY + 22, 0xFFFFC145);
			int secs = pendingRevert.remainingSeconds(System.currentTimeMillis());
			ops.drawText(
				this.font,
				Component.translatable("pixelscale.revert.prompt", secs).withStyle(ChatFormatting.GOLD),
				leftX + 6,
				barY + 7,
				0xFFFFD86B
			);
		} else if (isGuardBannerVisible()) {
			int barY = this.height - 54;
			int textEndX = leftX + CONTENT_W - 126;
			ops.fill(leftX, barY, textEndX, barY + 22, 0xCC2B1414);
			ops.fill(leftX, barY, leftX + CONTENT_W, barY + 1, 0xFFE85D5D);
			ops.fill(leftX, barY + 21, leftX + CONTENT_W, barY + 22, 0xFFE85D5D);
			PixelScaleRegressionGuard guard = PixelScaleRegressionGuard.get();
			ops.drawText(
				this.font,
				Component.translatable("pixelscale.guard.banner",
					guard.getLastAlertFgFps(), guard.getLastAlertBaselineFps()).withStyle(ChatFormatting.YELLOW),
				leftX + 6,
				barY + 7,
				0xFFFFD86B
			);
		}
	}

	private String formatLocalizedScreenStatus() {
		PixelScaleEngine engine = PixelScaleEngine.get();
		if (engine.isNonGlBackendActive()) {
			return Component.translatable("pixelscale.status.non_gl_backend", engine.getGraphicsBackendName()).getString();
		}
		return PixelScaleTelemetry.formatScreenStatus();
	}

	private void renderSubViewChrome(
		ScreenDrawOps ops,
		Component headerTitle,
		String subtitle,
		int subtitleColor,
		List<StyledLine> lines,
		int totalHeight,
		int panelBottom
	) {
		int centerX = this.width / 2;
		int leftX = centerX - (CONTENT_W / 2);

		ops.drawCentered(this.font, headerTitle, centerX, 7, 0xFFFFFFFF);
		int badgeW = Math.min(this.width - 16, this.font.width(subtitle) + 14);
		int badgeX = centerX - badgeW / 2;
		ops.fill(badgeX, 19, badgeX + badgeW, 34, 0x99111922);
		ops.drawCentered(this.font, Component.literal(subtitle), centerX, 23, subtitleColor);

		ops.fill(leftX, SUBVIEW_TOP, leftX + CONTENT_W, panelBottom, 0xB80E151E);
		ops.fill(leftX, SUBVIEW_TOP, leftX + CONTENT_W, SUBVIEW_TOP + 1, 0x664FD8B0);
		ops.fill(leftX, panelBottom - 1, leftX + CONTENT_W, panelBottom, 0x664FD8B0);

		int y = SUBVIEW_TOP + 6 - scrollOffset;
		for (StyledLine line : lines) {
			if (!line.text.isEmpty() && y >= SUBVIEW_TOP + 3 && (y + 9) <= panelBottom - 3) {
				if (line.header) {
					ops.fill(leftX + 6, y + 9, leftX + CONTENT_W - 6, y + 10, 0x334FD8B0);
				}
				ops.drawText(this.font, Component.literal(line.text), leftX + 8, y, line.color);
			}
			y += LINE_H;
		}

		int max = maxScroll();
		if (max > 0) {
			int trackX = leftX + CONTENT_W + 4;
			int trackH = Math.max(20, panelBottom - SUBVIEW_TOP);
			int thumbH = Math.max(16, (int) ((float) trackH * trackH / Math.max(trackH + 1, totalHeight)));
			int thumbY = SUBVIEW_TOP + (int) ((float) scrollOffset / max * (trackH - thumbH));
			ops.fill(trackX, SUBVIEW_TOP, trackX + 3, panelBottom, 0x55000000);
			ops.fill(trackX, thumbY, trackX + 3, thumbY + thumbH, 0xCC4FD8B0);
		}
	}

	@Override
	public void tick() {
		super.tick();
		if (viewMode == ViewMode.SETTINGS && pendingRevert.isExpired(System.currentTimeMillis())) {
			revertPendingNow();
		}
	}

	private void saveAndClose() {
		pendingRevert.keep();
		config.save();
		closeToParent();
	}

	@Override
	public void onClose() {
		if (viewMode == ViewMode.PROFILE_IMPORT) {
			pendingImport = null;
			exitSubView();
			return;
		}
		if (viewMode == ViewMode.TROUBLESHOOTING || viewMode == ViewMode.BENCHMARK) {
			exitSubView();
			return;
		}
		if (viewMode == ViewMode.WIZARD) {
			config.firstRunWizardCompleted = true;
			config.save();
			exitSubView();
			return;
		}
		if (pendingRevert.isPending()) {
			revertPendingNow();
		} else {
			config.save();
		}
		closeToParent();
	}

	@Override
	public void removed() {
		if (pendingRevert.isPending()) {
			revertPendingNow();
		}
		super.removed();
	}

	private record BoundControl(SettingDef<?> def, AbstractWidget widget, int baseY, Runnable syncValue) {
	}

	private record StyledLine(String text, int color, boolean header) {
		static final StyledLine SPACER = new StyledLine("", 0, false);
	}

	private static final class RegistryPercentSlider extends AbstractSliderButton {
		private final Component label;
		private final float min;
		private final float max;
		private final java.util.function.Consumer<Float> onChanged;

		RegistryPercentSlider(int x, int y, int w, int h, Component label, float min, float max, float initial, java.util.function.Consumer<Float> onChanged) {
			super(x, y, w, h, CommonComponents.EMPTY, clampNorm((initial - min) / Math.max(1e-5f, max - min)));
			this.label = label;
			this.min = min;
			this.max = max;
			this.onChanged = onChanged;
			updateMessage();
		}

		private static double clampNorm(double v) {
			return Math.max(0.0, Math.min(1.0, v));
		}

		private float currentValue() {
			return min + (float) this.value * (max - min);
		}

		void setSliderValue(float v) {
			double norm = clampNorm((v - min) / Math.max(1e-5f, max - min));
			if (Math.abs(this.value - norm) > 1e-4) {
				this.value = norm;
				updateMessage();
			}
		}

		@Override
		protected void updateMessage() {
			int pct = Math.round(currentValue() * 100.0f);
			setMessage(Component.translatable("pixelscale.format.percent", label, pct));
		}

		@Override
		protected void applyValue() {
			onChanged.accept(currentValue());
		}
	}

	private static final class RegistryIntSlider extends AbstractSliderButton {
		private final Component label;
		private final int min;
		private final int max;
		private final java.util.function.IntConsumer onChanged;

		RegistryIntSlider(int x, int y, int w, int h, Component label, int min, int max, int initial, java.util.function.IntConsumer onChanged) {
			super(x, y, w, h, CommonComponents.EMPTY, clampNorm((double) (initial - min) / Math.max(1, max - min)));
			this.label = label;
			this.min = min;
			this.max = max;
			this.onChanged = onChanged;
			updateMessage();
		}

		private static double clampNorm(double v) {
			return Math.max(0.0, Math.min(1.0, v));
		}

		private int currentValue() {
			return min + (int) Math.round(this.value * (max - min));
		}

		void setSliderValue(int v) {
			double norm = clampNorm((double) (v - min) / Math.max(1, max - min));
			if (Math.abs(this.value - norm) > 1e-4) {
				this.value = norm;
				updateMessage();
			}
		}

		@Override
		protected void updateMessage() {
			setMessage(Component.translatable("pixelscale.format.fps", label, currentValue()));
		}

		@Override
		protected void applyValue() {
			onChanged.accept(currentValue());
		}
	}
}
