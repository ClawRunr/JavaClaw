package ai.javaclaw.permissions.ui;

import ai.javaclaw.agent.ToolGrants;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.confirmdialog.ConfirmDialog;
import com.vaadin.flow.component.grid.ColumnTextAlign;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.grid.GridVariant;
import com.vaadin.flow.component.html.Anchor;
import com.vaadin.flow.component.html.H1;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * The tool permissions settings page, at {@code /ui/settings/tool-permissions}: the owner's active
 * "Always allow" and "Always deny" grants, each with a Revoke button that asks for confirmation.
 * A revoked grant stops deciding calls of its tool, which then asks again.
 *
 * <p>It reads and revokes grants through {@link ToolGrants}, the service the approval policy decides
 * calls with.
 */
@Route("settings/tool-permissions")
@PageTitle("Tool permissions · JavaClaw")
public class ToolPermissionsView extends VerticalLayout {

    /** Shown instead of the grid when there are no active grants. */
    static final String EMPTY = "No tool permissions yet. Choose \"Always allow\" or \"Always deny\" when the chat asks about a tool.";

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm");

    private final ToolGrants grants;
    private final ZoneId zone;
    private final Grid<ToolGrants.Grant> grid = new Grid<>();
    private final Paragraph empty = new Paragraph(EMPTY);

    /** Spring supplies the grants; times are shown in the server's time zone. */
    @Autowired
    public ToolPermissionsView(ToolGrants grants) {
        this(grants, ZoneId.systemDefault());
    }

    ToolPermissionsView(ToolGrants grants, ZoneId zone) {
        this.grants = grants;
        this.zone = zone;

        H1 title = new H1("Tool permissions");
        Paragraph description = new Paragraph("Tools you chose to always allow or always deny. They apply everywhere, "
                + "including messaging channels and scheduled tasks. Revoke one and the tool asks again.");
        Anchor back = new Anchor("/chat", "Back to chat");
        back.setRouterIgnore(true);

        grid.setId("tool-grants");
        grid.addThemeVariants(GridVariant.LUMO_ROW_STRIPES);
        grid.setAllRowsVisible(true);
        grid.addColumn(ToolGrants.Grant::tool).setHeader("Tool").setKey("tool").setAutoWidth(true);
        grid.addColumn(grant -> grant.effect() == ToolGrants.Effect.ALLOW ? "Always allow" : "Always deny")
                .setHeader("Permission").setKey("permission").setAutoWidth(true);
        grid.addColumn(grant -> format(grant.createdAt())).setHeader("Created").setKey("created").setAutoWidth(true);
        grid.addColumn(grant -> grant.lastUsedAt() == null ? "Never" : format(grant.lastUsedAt()))
                .setHeader("Last used").setKey("lastUsed").setAutoWidth(true);
        grid.addColumn(ToolGrants.Grant::useCount).setHeader("Times used").setKey("timesUsed")
                .setTextAlign(ColumnTextAlign.END).setAutoWidth(true);
        grid.addComponentColumn(this::revokeButton).setKey("revoke").setTextAlign(ColumnTextAlign.END).setAutoWidth(true);

        empty.setId("tool-grants-empty");

        setMaxWidth("960px");
        getStyle().set("margin", "0 auto");
        add(back, title, description, grid, empty);
        refresh();
    }

    /** Shows the active grants as they are now, or the empty state. */
    private void refresh() {
        List<ToolGrants.Grant> active = grants.active();
        grid.setItems(active);
        grid.setVisible(!active.isEmpty());
        empty.setVisible(active.isEmpty());
    }

    private Button revokeButton(ToolGrants.Grant grant) {
        Button revoke = new Button("Revoke", event -> confirmRevoke(grant));
        revoke.addThemeVariants(ButtonVariant.LUMO_ERROR, ButtonVariant.LUMO_SMALL);
        revoke.addClassName("revoke-grant");
        return revoke;
    }

    /** Asks before revoking: the tool asks again from then on. */
    private void confirmRevoke(ToolGrants.Grant grant) {
        String now = grant.effect() == ToolGrants.Effect.ALLOW ? " runs without asking." : " never runs.";
        ConfirmDialog dialog = new ConfirmDialog();
        dialog.setId("confirm-revoke");
        dialog.setHeader("Revoke this permission?");
        dialog.setText(grant.tool() + now + " Once you revoke this, it asks again.");
        dialog.setCancelable(true);
        dialog.setConfirmText("Revoke");
        dialog.setConfirmButtonTheme("error primary");
        dialog.addConfirmListener(event -> {
            grants.revoke(grant.id());
            refresh();
        });
        dialog.open();
    }

    private String format(Instant time) {
        return TIME.format(time.atZone(zone));
    }
}
