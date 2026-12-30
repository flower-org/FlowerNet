package com.flower.net.packetui.forms;

import com.flower.fxutils.Refreshable;
import com.flower.net.conntrack.ConnectionFilter;
import com.flower.net.conntrack.ConnectionListener;
import com.flower.net.packetui.MainApp;
import com.flower.net.packetui.server.ConnectionFilterDecider;
import com.flower.net.packetui.server.DnsUpstreamSettings;
import com.flower.net.packetui.server.ServerLifecycle;
import com.flower.net.packetui.server.Subnets;
import javafx.application.Platform;
import javafx.fxml.FXML;
import javafx.fxml.FXMLLoader;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.TextField;
import javafx.scene.layout.AnchorPane;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.annotation.Nullable;
import java.io.File;
import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.prefs.Preferences;

import static com.google.common.base.Preconditions.checkNotNull;

public class ServerForm extends AnchorPane implements Refreshable {
    private static final Logger LOGGER = LoggerFactory.getLogger(ServerForm.class);
    static final String INTERNAL_SUBNETS_PREF = "packetUiInternalSubnetsPref";

    enum State { STOPPED, STARTING, STARTED, STOPPING }

    final MainApp mainApp;
    final ConnectionFilterDecider decider;
    final ServerLifecycle lifecycle;
    /** UI thread only */
    State state = State.STOPPED;
    /** Longer than Netty's graceful shutdown, which normally ends after its 2 s quiet period */
    static final long SHUTDOWN_TIMEOUT_SECONDS = 30;

    // TODO: make configurable
    static final int DNS_PORT = 5300;

    @Nullable @FXML Button startButton;
    @Nullable @FXML Button stopButton;
    @Nullable @FXML TextField socketPathTextField;
    @Nullable @FXML TextField internalSubnetsTextField;
    @Nullable @FXML Button applyInternalSubnetsButton;
    /** What the decider currently uses; Apply is enabled only when the field says something else. */
    Subnets appliedSubnets = Subnets.EMPTY;

    @Nullable @FXML CheckBox customDnsCheckBox;
    @Nullable @FXML TextField dnsServerTextField;
    @Nullable @FXML ComboBox<DnsUpstreamSettings.Protocol> dnsProtocolComboBox;
    @Nullable @FXML TextField dnsCertificateTextField;
    @Nullable @FXML Button dnsCertificateBrowseButton;

    @Nullable Stage stage;

    public void setStage(Stage stage) {
        this.stage = stage;
    }

    public ServerForm(MainApp mainApp) {
        this.mainApp = mainApp;

        FXMLLoader fxmlLoader = new FXMLLoader(getClass().getResource("ServerForm.fxml"));
        fxmlLoader.setRoot(this);
        fxmlLoader.setController(this);

        try {
            fxmlLoader.load();
        } catch (IOException exception) {
            throw new RuntimeException(exception);
        }

        decider = new ConnectionFilterDecider();
        lifecycle = new ServerLifecycle(decider, ServerLifecycle.DNS_SERVER, DNS_PORT);
        loadInternalSubnets();
        loadDnsSettings();

        refreshContent();
    }

    public void addConnectionFilter(ConnectionFilter connectionFilter) {
        decider.addConnectionFilter(connectionFilter);
    }

    public void addConnectionListener(ConnectionListener connectionListener) {
        // TODO: implement
        // server.addConnectionListener(connectionListener);
    }

    /** Starts the servers in the background; the form shows the outcome when they're up or have failed. */
    public void startServer() {
        if (state != State.STOPPED) {
            return; // a double click, or Enter while an operation is running
        }
        String socketPathText = checkNotNull(socketPathTextField).getText().trim();
        DnsUpstreamSettings dnsSettings = dnsSettings();
        setState(State.STARTING);
        mainApp.setStatusText("Starting server...");
        // Every outcome is handled here; nothing waits on the returned future
        CompletableFuture<?> unused = lifecycle.start(socketPathText, dnsSettings)
                .whenComplete((started, error) -> Platform.runLater(() -> startFinished(started, error)));
    }

    void startFinished(@Nullable ServerLifecycle.Started started, @Nullable Throwable error) {
        if (started != null) {
            setState(State.STARTED);
            mainApp.setStatusText("Server started on " + started.socketPath() + ", DNS on 127.0.0.1 and ::1 port "
                    + started.dnsPort() + (started.dnsUpstream() == null ? "" : ", upstream " + started.dnsUpstream()));
            return;
        }
        setState(State.STOPPED);
        mainApp.setStatusText("Server failed to start");
        Throwable cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
        String message = cause instanceof ServerLifecycle.StartFailedException
                ? cause.getMessage()
                : "Failed to start server:\n" + cause;
        if (!(cause instanceof ServerLifecycle.StartFailedException)) {
            LOGGER.error("Failed to start server", cause);
        }
        new Alert(Alert.AlertType.ERROR, message, ButtonType.OK).showAndWait();
    }

    /** Stops the servers in the background; the form shows when they have stopped. */
    public void stopServer() {
        if (state != State.STARTED) {
            return;
        }
        setState(State.STOPPING);
        mainApp.setStatusText("Stopping server...");
        CompletableFuture<?> unused = lifecycle.stop().whenComplete((result, error) -> Platform.runLater(() -> {
            setState(State.STOPPED);
            mainApp.setStatusText("Server not running");
        }));
    }

    /** At exit: stops whatever is running, or still starting, and waits for it. */
    public void shutdown() {
        if (!lifecycle.stopAndWait(SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            LOGGER.warn("Servers didn't stop within {} s", SHUTDOWN_TIMEOUT_SECONDS);
        }
    }

    /** UI thread. Only a stopped server can be started or reconfigured, and only a started one stopped. */
    void setState(State state) {
        this.state = state;
        boolean stopped = state == State.STOPPED;
        checkNotNull(socketPathTextField).setDisable(!stopped);
        checkNotNull(startButton).setDisable(!stopped);
        checkNotNull(stopButton).setDisable(state != State.STARTED);
        updateDnsControls();
    }

    void loadDnsSettings() {
        CheckBox custom = checkNotNull(customDnsCheckBox);
        TextField serverField = checkNotNull(dnsServerTextField);
        ComboBox<DnsUpstreamSettings.Protocol> protocol = checkNotNull(dnsProtocolComboBox);
        TextField certificate = checkNotNull(dnsCertificateTextField);

        DnsUpstreamSettings settings = DnsUpstreamSettings.load(Preferences.userRoot());
        protocol.getItems().setAll(DnsUpstreamSettings.Protocol.values());
        custom.setSelected(settings.custom());
        serverField.setText(settings.server());
        protocol.setValue(settings.protocol());
        certificate.setText(settings.certificatePath());

        // Saved as typed; they're checked when the server starts
        custom.selectedProperty().addListener((observable, oldValue, newValue) -> dnsSettingsChanged());
        serverField.textProperty().addListener((observable, oldValue, newValue) -> dnsSettingsChanged());
        protocol.valueProperty().addListener((observable, oldValue, newValue) -> dnsSettingsChanged());
        certificate.textProperty().addListener((observable, oldValue, newValue) -> dnsSettingsChanged());
        updateDnsControls();
    }

    DnsUpstreamSettings dnsSettings() {
        // The protocol is passed as selected, even if nothing is: it's never guessed
        return new DnsUpstreamSettings(checkNotNull(customDnsCheckBox).isSelected(),
                checkNotNull(dnsServerTextField).getText().trim(),
                checkNotNull(dnsProtocolComboBox).getValue(),
                checkNotNull(dnsCertificateTextField).getText().trim());
    }

    void dnsSettingsChanged() {
        dnsSettings().save(Preferences.userRoot());
        updateDnsControls();
    }

    /** The upstream can't change under a running server; the certificate only matters for custom DNS over TLS. */
    void updateDnsControls() {
        boolean isStarted = state != State.STOPPED;
        boolean custom = checkNotNull(customDnsCheckBox).isSelected();
        boolean noCertificate = isStarted || !custom
                || checkNotNull(dnsProtocolComboBox).getValue() != DnsUpstreamSettings.Protocol.TLS;
        checkNotNull(customDnsCheckBox).setDisable(isStarted);
        checkNotNull(dnsServerTextField).setDisable(isStarted || !custom);
        checkNotNull(dnsProtocolComboBox).setDisable(isStarted || !custom);
        checkNotNull(dnsCertificateTextField).setDisable(noCertificate);
        checkNotNull(dnsCertificateBrowseButton).setDisable(noCertificate);
    }

    public void browseDnsCertificate() {
        TextField certificate = checkNotNull(dnsCertificateTextField);
        FileChooser fileChooser = new FileChooser();
        fileChooser.setTitle("DNS server certificate (PEM)");
        fileChooser.getExtensionFilters().addAll(
                new FileChooser.ExtensionFilter("PEM certificates", "*.pem", "*.crt", "*.cer"),
                new FileChooser.ExtensionFilter("All files", "*"));
        File current = new File(certificate.getText().trim());
        File folder = current.getParentFile();
        if (folder != null && folder.isDirectory()) {
            fileChooser.setInitialDirectory(folder);
        }
        File file = fileChooser.showOpenDialog(getScene() == null ? null : getScene().getWindow());
        if (file != null) {
            certificate.setText(file.getPath());
        }
    }

    void loadInternalSubnets() {
        TextField textField = checkNotNull(internalSubnetsTextField);
        textField.textProperty().addListener((observable, oldText, newText) -> updateApplyInternalSubnetsButton());
        String text = Preferences.userRoot().get(INTERNAL_SUBNETS_PREF, "");
        try {
            appliedSubnets = Subnets.parse(text);
            decider.setInternalSubnets(appliedSubnets);
        } catch (IllegalArgumentException e) {
            LOGGER.warn("Ignoring invalid saved internal subnets '{}': {}", text, e.getMessage());
        }
        textField.setText(text);
        updateApplyInternalSubnetsButton();
    }

    /** Enabled when the field differs from the applied subnets, or is invalid (so Apply shows the error). */
    void updateApplyInternalSubnetsButton() {
        boolean nothingToApply;
        try {
            nothingToApply = Subnets.parse(checkNotNull(internalSubnetsTextField).getText()).toString()
                    .equals(appliedSubnets.toString());
        } catch (IllegalArgumentException e) {
            nothingToApply = false;
        }
        checkNotNull(applyInternalSubnetsButton).setDisable(nothingToApply);
    }

    public void applyInternalSubnets() {
        if (checkNotNull(applyInternalSubnetsButton).isDisable()) {
            return; // Enter in the field with nothing to apply
        }
        TextField textField = checkNotNull(internalSubnetsTextField);
        Subnets subnets;
        try {
            subnets = Subnets.parse(textField.getText());
        } catch (IllegalArgumentException e) {
            new Alert(Alert.AlertType.ERROR, "Invalid internal subnets:\n" + e.getMessage(), ButtonType.OK).showAndWait();
            return;
        }
        decider.setInternalSubnets(subnets);
        appliedSubnets = subnets;
        String normalized = subnets.toString();
        textField.setText(normalized);
        Preferences.userRoot().put(INTERNAL_SUBNETS_PREF, normalized);
        mainApp.setStatusText(subnets.isEmpty() ? "Internal subnets cleared" : "Internal subnets: " + normalized);
    }

    @Override
    public void refreshContent() {
    }

    public void notImplemented() {
        Alert alert = new Alert(Alert.AlertType.INFORMATION, "Function not implemented yet", ButtonType.OK);
        alert.showAndWait();
    }
}