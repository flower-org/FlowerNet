package com.flower.net.ruler.forms.traffic;

import javafx.scene.control.CheckBox;
import javafx.scene.control.TextField;

import java.util.ArrayList;
import java.util.List;

import static com.google.common.base.Preconditions.checkNotNull;

/**
 * The benchmark's only window into Ruler's package-private state: it configures a {@link TrafficControlForm} the way
 * a user would through its controls, and reads back what the form shows. If an optimization renames or restructures
 * these internals, this is the one benchmark class to update. UI thread only.
 */
public final class BenchmarkAccess {
    private BenchmarkAccess() { }

    /** What the user would set in the Traffic Control tab. */
    public record Settings(String filteringMode, boolean allowDirectIp, String autoAdd,
                           boolean statsCapture, int statsLimit, boolean rawCapture, int rawLimit) { }

    public static final String MODE_ALLOW = TrafficControlForm.ALLOW;
    public static final String AUTO_ADD_NONE = TrafficControlForm.AUTO_ADD_NONE;
    public static final String AUTO_ADD_ALLOW = TrafficControlForm.AUTO_ADD_ALLOW;

    public static void configure(TrafficControlForm form, Settings settings) {
        checkNotNull(form.filteringModeComboBox).setValue(settings.filteringMode());
        checkNotNull(form.allowDirectIpAccessCheckBox).setSelected(settings.allowDirectIp());
        checkNotNull(form.autoAddComboBox).setValue(settings.autoAdd());
        // A fresh, empty, active list, selected: the auto-add target
        form.newRuleList();

        CaptureStatsForm stats = statsForm(form);
        setCapture(stats.captureRequestsCheckBox, stats.maxRequests, settings.statsCapture(), settings.statsLimit());
        RawCaptureForm raw = rawForm(form);
        setCapture(raw.captureRequestsCheckBox, raw.maxRequests, settings.rawCapture(), settings.rawLimit());
    }

    private static void setCapture(@javax.annotation.Nullable CheckBox checkBox,
                                   @javax.annotation.Nullable TextField limit, boolean enabled, int max) {
        checkNotNull(limit).setText(Integer.toString(max));
        checkNotNull(checkBox).setSelected(enabled);
    }

    /** Shows the given capture tab, as a user watching it would. */
    public static void showCaptureTab(TrafficControlForm form, boolean raw) {
        checkNotNull(form.captureTabPane).getSelectionModel().select(raw ? 1 : 0);
    }

    static CaptureStatsForm statsForm(TrafficControlForm form) {
        for (CaptureForm captureForm : form.captureForms) {
            if (captureForm instanceof CaptureStatsForm stats) {
                return stats;
            }
        }
        throw new IllegalStateException("no Capture Stats tab");
    }

    static RawCaptureForm rawForm(TrafficControlForm form) {
        for (CaptureForm captureForm : form.captureForms) {
            if (captureForm instanceof RawCaptureForm raw) {
                return raw;
            }
        }
        throw new IllegalStateException("no Raw Capture tab");
    }

    /** Empties both capture tables, as their Clear buttons do. */
    public static void clearCaptures(TrafficControlForm form) {
        statsForm(form).clearCapturedData();
        rawForm(form).clearCapturedData();
    }

    /** The form's own counters, as they stand now. */
    public record Counters(long total, long allowed, long prohibited) { }

    public static Counters counters(TrafficControlForm form) {
        return new Counters(form.totalConnections.get(), form.allowedConnections.get(),
                form.prohibitedConnections.get());
    }

    /** One row of the Capture Stats table. */
    public record StatsRow(String host, int port, long count) { }

    public static List<StatsRow> statsRows(TrafficControlForm form) {
        List<StatsRow> rows = new ArrayList<>();
        for (CaptureStatsEntry entry : statsForm(form).capturedRequests) {
            rows.add(new StatsRow(entry.getHost(), entry.getPort(), entry.getCount()));
        }
        return rows;
    }

    /** One row of the Raw Capture table, oldest first. */
    public record RawRow(String host, int port) { }

    public static List<RawRow> rawRows(TrafficControlForm form) {
        List<RawRow> rows = new ArrayList<>();
        for (CapturedRequest request : rawForm(form).capturedRequests) {
            rows.add(new RawRow(request.getHost(), request.getPort()));
        }
        return rows;
    }

    /** Address rules in the selected (auto-add target) list. */
    public static int targetListAddressRules(TrafficControlForm form) {
        RuleListForm target = checkNotNull(form.selectedRuleList, "no rule list selected");
        return target.getRules().addressRecords().size();
    }
}
