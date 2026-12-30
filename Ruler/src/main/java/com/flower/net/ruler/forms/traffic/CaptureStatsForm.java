package com.flower.net.ruler.forms.traffic;

import com.flower.net.conntrack.ConnectionFilter;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.collections.transformation.SortedList;
import javafx.event.EventTarget;
import javafx.fxml.FXML;
import javafx.fxml.FXMLLoader;
import javafx.scene.control.CheckBox;
import javafx.scene.Node;
import javafx.scene.control.CheckMenuItem;
import javafx.scene.control.Label;
import javafx.scene.control.MenuButton;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.control.TextFormatter;
import javafx.scene.control.skin.TableHeaderRow;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.AnchorPane;

import javax.annotation.Nullable;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.prefs.Preferences;

import static com.google.common.base.Preconditions.checkNotNull;

/** Like RawCaptureForm, but shows captured requests aggregated by destination host:port */
public class CaptureStatsForm extends AnchorPane implements CaptureForm {
    final static String CAPTURE_FLAG_PREF = "captureStatsFlagPref";
    final static int DEFAULT_MAX_REQUESTS = 50;

    record EntryKey(String host, int port) {}

    /** Max number of host:port entries */
    @Nullable @FXML TextField maxRequests;
    @Nullable @FXML CheckBox captureRequestsCheckBox;
    @Nullable @FXML TableView<CaptureStatsEntry> capturedRequestsTable;
    @Nullable @FXML TableColumn<CaptureStatsEntry, Number> lastAccessColumn;
    /**
     * Shown entries in creation order. Changes to an entry's values don't move it in the table: see resort().
     * While the table is frozen these stay as they are, and statistics count on in {@link #model}.
     */
    final ObservableList<CaptureStatsEntry> capturedRequests = FXCollections.observableArrayList();
    /** The table's view of the entries, in the sort order the user picked */
    final SortedList<CaptureStatsEntry> sortedEntries = new SortedList<>(capturedRequests);
    /** Counts requests into the shown entries, or into private copies while the table is frozen */
    final CaptureStatsModel model = new CaptureStatsModel(capturedRequests);
    /** Freezes the table while the user clicks in it, so rows don't move under the mouse */
    final ClickFreeze clickFreeze = new ClickFreeze(this::freezeTable, this::resumeTable);
    /** Shown only while the table is frozen; always takes its space, so nothing shifts */
    @Nullable @FXML Label pausedLabel;
    /** Requests from connection threads waiting for the UI thread */
    final UiBatcher<CapturedRequest> pendingCaptures = new UiBatcher<>(this::addCaptures);
    @Nullable @FXML MenuButton captureFilterMenuButton;
    @Nullable @FXML CheckMenuItem matchedAllowedMenuItem;
    @Nullable @FXML CheckMenuItem matchedProhibitedMenuItem;
    @Nullable @FXML CheckMenuItem unmatchedAllowedMenuItem;
    @Nullable @FXML CheckMenuItem unmatchedProhibitedMenuItem;
    @Nullable ConnectionFilter connectionFilter;
    /** Mirrors the capture checkbox so connection threads can skip work without touching the UI */
    volatile boolean captureEnabled;

    final Preferences preferences;

    /** @param preferences the app's node to keep the capture flag in */
    public CaptureStatsForm(Preferences preferences) {
        this.preferences = preferences;
        FXMLLoader fxmlLoader = new FXMLLoader(getClass().getResource("CaptureStatsForm.fxml"));
        fxmlLoader.setRoot(this);
        fxmlLoader.setController(this);

        try {
            fxmlLoader.load();
        } catch (IOException exception) {
            throw new RuntimeException(exception);
        }

        TableView<CaptureStatsEntry> table = checkNotNull(capturedRequestsTable);
        table.setItems(sortedEntries);
        // Replaces the default policy, which only accepts a SortedList bound to the table's comparator
        table.setSortPolicy(sortedTable -> {
            resort();
            return true;
        });
        AccessRowStyle.installObservable(table, CaptureStatsEntry::accessProperty);
        // A filter, so the table freezes before the press selects anything; the header (sorting) doesn't count
        table.addEventFilter(MouseEvent.MOUSE_PRESSED, event -> {
            if (event.getButton() == MouseButton.PRIMARY && isInTableBody(event.getTarget(), table)) {
                clickFreeze.press();
            }
        });
        // Most recently accessed first (sortType is DESCENDING in FXML)
        table.getSortOrder().add(checkNotNull(lastAccessColumn));

        checkNotNull(lastAccessColumn).setCellFactory(column -> new TableCell<>() {
            @Override
            protected void updateItem(@Nullable Number timestamp, boolean empty) {
                super.updateItem(timestamp, empty);
                setText(empty || timestamp == null ? null : CapturedRequest.formatTimestamp(timestamp.longValue()));
            }
        });

        checkNotNull(maxRequests).setTextFormatter(new TextFormatter<String>(
                change -> change.getControlNewText().matches("\\d*") ? change : null));

        CheckBox captureCheckBox = checkNotNull(captureRequestsCheckBox);
        captureCheckBox.setSelected(preferences.getBoolean(CAPTURE_FLAG_PREF, true));
        captureEnabled = captureCheckBox.isSelected();
        captureCheckBox.selectedProperty().addListener((obs, oldValue, newValue) -> {
            captureEnabled = newValue;
            preferences.putBoolean(CAPTURE_FLAG_PREF, newValue);
        });

        captureFilterChange();
    }

    @Override
    public void setConnectionFilter(ConnectionFilter connectionFilter) {
        this.connectionFilter = connectionFilter;
    }

    void withSelectedCapture(BiConsumer<ConnectionFilter, CaptureStatsEntry> action) {
        CaptureStatsEntry capturedRequest = checkNotNull(capturedRequestsTable).getSelectionModel().getSelectedItem();
        if (capturedRequest != null) {
            action.accept(checkNotNull(connectionFilter, "CaptureStatsForm: setConnectionFilter() was not called"),
                    capturedRequest);
        }
    }

    public void allowCapture() {
        withSelectedCapture((filter, request) -> filter.allow(request.getHost(), request.getPort()));
    }

    public void denyCapture() {
        withSelectedCapture((filter, request) -> filter.deny(request.getHost(), request.getPort()));
    }

    public void allowCaptureHost() {
        withSelectedCapture((filter, request) -> filter.allowHost(request.getHost()));
    }

    public void denyCaptureHost() {
        withSelectedCapture((filter, request) -> filter.denyHost(request.getHost()));
    }

    public void allowCapturePort() {
        withSelectedCapture((filter, request) -> filter.allowPort(request.getPort()));
    }

    public void denyCapturePort() {
        withSelectedCapture((filter, request) -> filter.denyPort(request.getPort()));
    }

    public CaptureFilter getCaptureFilter() {
        boolean matchedAllowed = checkNotNull(matchedAllowedMenuItem).isSelected();
        boolean matchedProhibited = checkNotNull(matchedProhibitedMenuItem).isSelected();
        boolean unmatchedAllowed = checkNotNull(unmatchedAllowedMenuItem).isSelected();
        boolean unmatchedProhibited = checkNotNull(unmatchedProhibitedMenuItem).isSelected();

        return new CaptureFilter(matchedAllowed, matchedProhibited, unmatchedAllowed, unmatchedProhibited);
    }

    /** Removes every entry, and ends a freeze: there's nothing left to hold still */
    public void clearCapturedData() {
        model.clear();
        clickFreeze.resumeNow();
    }

    /**
     * Removes the selected entry right away, even while frozen; it reappears (counting from 1) only if the host:port
     * is accessed again
     */
    public void removeSelectedEntry() {
        CaptureStatsEntry entry = checkNotNull(capturedRequestsTable).getSelectionModel().getSelectedItem();
        if (entry != null) {
            model.remove(entry);
        }
    }

    /** Whether a press on {@code target} is in the table's rows area (rows, empty space, scroll bars), not its header */
    static boolean isInTableBody(@Nullable EventTarget target, TableView<?> table) {
        for (Node node = target instanceof Node n ? n : null; node != null; node = node.getParent()) {
            if (node instanceof TableHeaderRow) {
                return false;
            }
            if (node == table) {
                return true;
            }
        }
        return false;
    }

    /** The first press: the shown rows stop changing */
    void freezeTable() {
        model.freeze();
        checkNotNull(pausedLabel).setVisible(true);
    }

    /**
     * No press for {@link ClickFreeze#FREEZE_MILLIS}, or an explicit action: everything that happened since the freeze
     * reaches the table at once. The selected entry stays selected if it's still there.
     */
    void resumeTable() {
        TableView<CaptureStatsEntry> table = checkNotNull(capturedRequestsTable);
        CaptureStatsEntry selected = table.getSelectionModel().getSelectedItem();
        if (model.resume()) {
            resort();
        }
        if (selected != null && table.getSelectionModel().getSelectedItem() != selected) {
            if (capturedRequests.contains(selected)) {
                table.getSelectionModel().select(selected);
            } else {
                table.getSelectionModel().clearSelection();
            }
        }
        checkNotNull(pausedLabel).setVisible(false);
    }

    /** Thread-safe. Callers may check this before building a CapturedRequest. */
    @Override
    public boolean isCaptureEnabled() {
        return captureEnabled;
    }

    /**
     * Thread-safe: may be called from connection threads. Counts the request towards its host:port entry
     * if capture is on and the filter matches.
     * The caller decides what is worth capturing (e.g. skips re-checks of existing connections, where from == null).
     * Requests reach the table in batches, at most one UI task at a time.
     */
    @Override
    public void addCapture(CapturedRequest capturedRequest) {
        if (!captureEnabled) {
            return;
        }
        pendingCaptures.add(capturedRequest);
    }

    /** UI thread. Same result as adding the requests one at a time, in order. */
    void addCaptures(List<CapturedRequest> batch) {
        // Re-checked: capture may have been turned off while these were queued
        if (!captureEnabled) {
            return;
        }
        CaptureFilter captureFilter = getCaptureFilter();
        List<CapturedRequest> matched = new ArrayList<>(batch.size());
        for (CapturedRequest capturedRequest : batch) {
            if (captureFilter.matchCapturedRecord(capturedRequest.getAccess(), capturedRequest.isRuleMatched())) {
                matched.add(capturedRequest);
            }
        }
        if (model.add(matched, getMaxRequests())) {
            resort();
        }
    }

    /**
     * Sorts the table again by the columns the user picked; selection follows the selected entry. UI thread only.
     * Entries are re-sorted once per batch, not on every change to their values: with a bound comparator and an
     * extractor, the SortedList re-sorted the whole list for each changed entry.
     */
    void resort() {
        Comparator<CaptureStatsEntry> comparator = checkNotNull(capturedRequestsTable).getComparator();
        // A new comparator instance, even for the same columns, is what makes the SortedList sort again
        sortedEntries.setComparator(comparator == null ? null : new Resort<>(comparator));
    }

    /** A distinct instance per sort request; compares as the table's comparator does */
    static final class Resort<T> implements Comparator<T> {
        final Comparator<T> comparator;

        Resort(Comparator<T> comparator) {
            this.comparator = comparator;
        }

        @Override
        public int compare(T a, T b) {
            return comparator.compare(a, b);
        }
    }

    /** Falls back to the default if the field is empty or out of int range (it only accepts digits) */
    int getMaxRequests() {
        try {
            return Integer.parseInt(checkNotNull(maxRequests).getText());
        } catch (NumberFormatException e) {
            return DEFAULT_MAX_REQUESTS;
        }
    }

    /** An explicit change: ends a freeze, so the table shows exactly what the new filter lets through */
    public void captureFilterChange() {
        clickFreeze.resumeNow();
        checkNotNull(captureFilterMenuButton).textProperty().set(getCaptureFilter().toString());
        removeFilteredOutEntries();
    }

    /**
     * Rules changed, by the user or by auto-add. While frozen, only the counted copies are re-evaluated; the shown
     * results catch up when the table resumes.
     */
    @Override
    public void rulesChanged(RuleEvaluator evaluator) {
        boolean live = model.reevaluate(evaluator);
        removeFilteredOutEntries();
        if (live) {
            // The filter result column may be the sort column
            resort();
        }
    }

    /** Removes entries whose current result no longer passes the capture filter */
    void removeFilteredOutEntries() {
        CaptureFilter captureFilter = getCaptureFilter();
        model.removeIf(entry -> !captureFilter.matchCapturedRecord(entry.getAccess(), entry.isRuleMatched()));
    }
}
