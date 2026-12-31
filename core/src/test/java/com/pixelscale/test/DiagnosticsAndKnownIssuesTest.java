package com.pixelscale.test;

import com.pixelscale.client.config.PixelScaleConfig;
import com.pixelscale.client.diagnostics.PixelScaleDiagnostics;
import com.pixelscale.client.diagnostics.PixelScaleKnownIssues;
import com.pixelscale.client.diagnostics.PixelScaleWizardController;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class DiagnosticsAndKnownIssuesTest {

	@Test
	void diagnosticReportStripsPersonalDataPathsIpsAndColorCodes() {
		PixelScaleConfig cfg = new PixelScaleConfig();
		cfg.enabled = true;
		cfg.frameGenMode = PixelScaleConfig.FrameGenMode.ON_2X;
		cfg.upscaleMode = PixelScaleConfig.UpscaleMode.FSR3_TEMPORAL;
		cfg.upscaleQuality = PixelScaleConfig.UpscaleQuality.QUALITY;

		PixelScaleDiagnostics.Snapshot snap = new PixelScaleDiagnostics.Snapshot(
			"1.4.1",
			"26.4",
			"Fabric",
			"Vulkan",
			"AMD Radeon RX 6600 (C:\\Users\\Furkan\\AppData\\driver.dll)",
			"AMD 26.11.2 /home/alice/mesa-26/libvulkan.so 192.168.1.42:25565",
			"iris 1.12.4+mc26.4",
			true,
			"sodium 0.9.4+mc26.4",
			"\u00A7b[PixelScale [Vulkan]] \u00A7aFG 2x (60->120 fps) 2001:0db8:85a3:0000:0000:8a2e:0370:7334 /Users/bob/Library/mc Furkan",
			cfg
		);

		String report = PixelScaleDiagnostics.buildReport(snap, "Furkan");

		// Required sections & technical metadata must remain intact
		assertTrue(report.contains("Mod Version: 1.4.1"));
		assertTrue(report.contains("Minecraft: 26.4"));
		assertTrue(report.contains("Loader: Fabric"));
		assertTrue(report.contains("Backend: Vulkan"));
		assertTrue(report.contains("AMD Radeon RX 6600"));
		assertTrue(report.contains("iris 1.12.4+mc26.4"));
		assertTrue(report.contains("sodium 0.9.4+mc26.4"));
		assertTrue(report.contains("frameGenMode=ON_2X"));
		assertTrue(report.contains("upscaleMode=FSR3_TEMPORAL"));

		// Zero PII, zero paths, zero IPs, zero MC formatting codes
		assertFalse(report.toLowerCase().contains("furkan"), "Username leaked: " + report);
		assertFalse(report.contains("C:\\Users"), "Windows path leaked: " + report);
		assertFalse(report.contains("/home/alice"), "Linux home path leaked: " + report);
		assertFalse(report.contains("/Users/bob"), "macOS home path leaked: " + report);
		assertFalse(report.contains("192.168.1.42"), "IPv4 leaked: " + report);
		assertFalse(report.contains("2001:0db8"), "IPv6 leaked: " + report);
		assertFalse(report.contains("\u00A7"), "MC formatting code leaked: " + report);
	}

	@Test
	void disabledDiagnosticToolsReturnsEmptyReport() {
		PixelScaleConfig cfg = PixelScaleConfig.get();
		boolean prev = cfg.enableDiagnosticTools;
		try {
			cfg.enableDiagnosticTools = false;
			assertEquals("", PixelScaleDiagnostics.buildLiveReport());
		} finally {
			cfg.enableDiagnosticTools = prev;
		}
	}

	@Test
	void defaultKnownIssuesJsonContainsOnlyEvidenceBackedEntriesAndMatchesInstalledMods() {
		List<PixelScaleKnownIssues.ModWarning> defaultWarnings = PixelScaleKnownIssues.loadDefault();
		assertNotNull(defaultWarnings);
		assertEquals(1, defaultWarnings.size());
		assertEquals("distanthorizons", defaultWarnings.get(0).modId());
		assertTrue(PixelScaleKnownIssues.matchInstalledMods(defaultWarnings, Set.of("sodium", "iris")::contains).isEmpty());
		assertEquals(1, PixelScaleKnownIssues.matchInstalledMods(defaultWarnings, Set.of("distanthorizons")::contains).size());

		String sampleJson = """
			{
			  "schemaVersion": 1,
			  "modWarnings": [
			    {
			      "modId": "example_conflict",
			      "title": "Example Conflict",
			      "summary": "Hooks the same render target.",
			      "workaround": "Disable duplicate hook."
			    },
			    {
			      "modId": "not_installed_mod",
			      "title": "Other Mod",
			      "summary": "Not loaded.",
			      "workaround": "N/A"
			    }
			  ]
			}
			""";
		List<PixelScaleKnownIssues.ModWarning> parsed = PixelScaleKnownIssues.parse(sampleJson);
		assertEquals(2, parsed.size());

		Set<String> loaded = Set.of("example_conflict", "sodium");
		List<PixelScaleKnownIssues.ModWarning> matched = PixelScaleKnownIssues.matchInstalledMods(parsed, loaded::contains);
		assertEquals(1, matched.size());
		assertEquals("example_conflict", matched.get(0).modId());

		assertTrue(PixelScaleKnownIssues.parse("not valid json").isEmpty());
	}

	@Test
	void wizardAbVerdictAndConfigRestorationWithoutPersistence() {
		PixelScaleWizardController.AbResult benefit = PixelScaleWizardController.evaluateAb(60.0f, 108.0f);
		assertEquals(PixelScaleWizardController.AbVerdict.BENEFIT, benefit.verdict());
		assertEquals(80.0f, benefit.gainPercent(), 0.1f);

		PixelScaleWizardController.AbResult noBenefit = PixelScaleWizardController.evaluateAb(60.0f, 64.0f);
		assertEquals(PixelScaleWizardController.AbVerdict.NO_BENEFIT, noBenefit.verdict());

		PixelScaleWizardController.AbResult invalid = PixelScaleWizardController.evaluateAb(0.0f, 90.0f);
		assertEquals(PixelScaleWizardController.AbVerdict.NO_BENEFIT, invalid.verdict());

		// Fresh default config never auto-opens wizard on world join and blocks Apply before test runs
		PixelScaleConfig defaultCfg = new PixelScaleConfig();
		PixelScaleWizardController defaultWizard = new PixelScaleWizardController();
		assertFalse(defaultCfg.autoOpenFirstRunWizard);
		assertFalse(defaultWizard.shouldAutoOpenOnWorldJoin(defaultCfg, true, false));
		assertFalse(defaultWizard.canApplyRecommended());

		// Disabled wizard does zero work
		PixelScaleConfig disabledCfg = new PixelScaleConfig();
		disabledCfg.enableFirstRunWizard = false;
		disabledCfg.autoOpenFirstRunWizard = true;
		disabledCfg.firstRunWizardCompleted = false;
		PixelScaleWizardController wizardDisabled = new PixelScaleWizardController();
		assertFalse(wizardDisabled.shouldAutoOpenOnWorldJoin(disabledCfg, true, false));
		wizardDisabled.startAbTest(disabledCfg, 1_000L);
		assertFalse(wizardDisabled.isAbTestRunning());

		// Enabled wizard runs 15s A/B test and restores original user settings verbatim
		PixelScaleConfig cfg = new PixelScaleConfig();
		cfg.enableFirstRunWizard = true;
		cfg.enabled = false;
		cfg.frameGenMode = PixelScaleConfig.FrameGenMode.ON_3X;
		cfg.activeProfile = PixelScaleConfig.Profile.QUALITY;
		cfg.useDepthReprojection = false;
		cfg.negativeMipBias = false;

		PixelScaleWizardController wizard = new PixelScaleWizardController();
		assertFalse(wizard.canApplyRecommended(), "Wizard must not allow applying preset before A/B test completes");
		long t = 10_000L;
		wizard.startAbTest(cfg, t);
		assertTrue(wizard.isAbTestRunning());
		assertFalse(wizard.canApplyRecommended());
		assertEquals(PixelScaleWizardController.AbPhase.MEASURING_OFF, wizard.getPhase());

		// Sample phase 1 (7.5s at 60 FPS)
		for (int i = 1; i <= 30; i++) {
			t += 250L;
			wizard.tickAbTest(cfg, true, 60, t);
		}
		assertEquals(PixelScaleWizardController.AbPhase.MEASURING_ON, wizard.getPhase());

		// Sample phase 2 (7.5s at 110 FPS)
		for (int i = 1; i <= 30; i++) {
			t += 250L;
			wizard.tickAbTest(cfg, true, 110, t);
		}
		assertFalse(wizard.isAbTestRunning());
		assertEquals(PixelScaleWizardController.AbPhase.FINISHED, wizard.getPhase());
		assertTrue(wizard.canApplyRecommended(), "Wizard may offer Apply Preset only after A/B test finishes");
		assertTrue(wizard.consumePendingReopenWizard());
		assertNotNull(wizard.getLastResult());
		assertEquals(PixelScaleWizardController.AbVerdict.BENEFIT, wizard.getLastResult().verdict());

		// Original user settings must be restored verbatim
		assertFalse(cfg.enabled);
		assertEquals(PixelScaleConfig.FrameGenMode.ON_3X, cfg.frameGenMode);
		assertEquals(PixelScaleConfig.Profile.QUALITY, cfg.activeProfile);
		assertFalse(cfg.useDepthReprojection);
		assertFalse(cfg.negativeMipBias);
	}

	@Test
	void faz2FeatureFlagsSurviveConfigRoundTrip(@TempDir Path tempDir) {
		PixelScaleConfig.setConfigDir(tempDir);
		try {
			PixelScaleConfig cfg = new PixelScaleConfig();
			cfg.enableFirstRunWizard = false;
			cfg.autoOpenFirstRunWizard = true;
			cfg.firstRunWizardCompleted = true;
			cfg.enableRegressionGuard = false;
			cfg.enableDiagnosticTools = false;
			cfg.enableTroubleshootingScreen = false;
			cfg.save();

			PixelScaleConfig reloaded = PixelScaleConfig.load();
			assertFalse(reloaded.enableFirstRunWizard);
			assertTrue(reloaded.autoOpenFirstRunWizard);
			assertTrue(reloaded.firstRunWizardCompleted);
			assertFalse(reloaded.enableRegressionGuard);
			assertFalse(reloaded.enableDiagnosticTools);
			assertFalse(reloaded.enableTroubleshootingScreen);
		} finally {
			PixelScaleConfig.setConfigDir(null);
		}
	}
}
