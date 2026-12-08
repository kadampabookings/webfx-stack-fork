package dev.webfx.stack.db.query.cli;

import dev.webfx.extras.type.DerivedType;
import dev.webfx.extras.type.PrimType;
import dev.webfx.extras.type.Type;
import dev.webfx.extras.type.Types;
import dev.webfx.stack.orm.datasourcemodel.service.DataSourceModelService;
import dev.webfx.stack.orm.domainmodel.DataSourceModel;
import dev.webfx.stack.orm.domainmodel.DomainClass;
import dev.webfx.stack.orm.domainmodel.DomainField;
import dev.webfx.stack.orm.domainmodel.DomainModel;

import java.util.Comparator;
import java.util.List;

/**
 * What the server's model holds, for whichever front end is asking.
 *
 * <h3>Why this is shared rather than written twice</h3>
 *
 * <p>The window grew a model browser first and the terminal followed. Two renderings of the same thing
 * drift — one learns that a type can throw, the other does not, and from then on the same field reads
 * differently depending on which tool you opened. So the awkward parts live here once: how a field's type
 * is spelled, which classes exist, and how a typed name is resolved to one. The presentation stays with
 * each front end, because a {@code TableView} and a terminal grid are not the same problem.
 *
 * <h3>It needs no connection</h3>
 *
 * <p>The model is a snapshot resource in the build, decoded at boot because statements are compiled
 * against it anyway. So everything here answers with no session, no server and no network — which is most
 * of what anybody opens a schema tree for.
 *
 * <h3>And it is the MODEL, not the database</h3>
 *
 * <p>A table with no entity class ({@code series}, {@code mate_invite_token}, {@code webauthn_credential},
 * {@code bo_device}) is absent here entirely, and a column missing from the snapshot does not resolve in
 * DQL whatever the database holds. Callers are expected to say so where they show this; the authority for
 * the tables themselves is {@code scripts/kbs-database-structure.sql}.
 *
 * @author Claude Code
 */
public final class DomainModelDescription {

    /** The columns describing a field, in the order both front ends show them. */
    public static final String[] FIELD_HEADERS = {"field", "column", "type", "→"};

    private DomainModelDescription() {
    }

    /**
     * Every class the model holds, by name, or an empty list when it cannot be read — never an exception.
     *
     * <p>Ordered by name rather than by id: this is read as a list of what exists, and a list that
     * reorders itself between two readings is one nobody trusts.
     */
    public static List<DomainClass> classes(Object dataSourceId) {
        try {
            DataSourceModel model = DataSourceModelService.getDataSourceModel(dataSourceId);
            DomainModel domainModel = model == null ? null : model.getDomainModel();
            if (domainModel == null)
                return List.of();
            return domainModel.getAllClasses().stream()
                .sorted(Comparator.comparing(DomainClass::getName))
                .toList();
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    /** The one class with this name, ignoring case, or null. */
    public static DomainClass exactly(Object dataSourceId, String name) {
        for (DomainClass domainClass : classes(dataSourceId))
            if (domainClass.getName().equalsIgnoreCase(name))
                return domainClass;
        return null;
    }

    /** Every class whose name contains this text, ignoring case. */
    public static List<DomainClass> matching(Object dataSourceId, String text) {
        String wanted = text == null ? "" : text.trim().toLowerCase();
        return classes(dataSourceId).stream()
            .filter(c -> wanted.isEmpty() || c.getName().toLowerCase().contains(wanted))
            .toList();
    }

    /**
     * One field of one class, with everything a caller needs to reason about it and no model type.
     *
     * <p>Here rather than in the caller because the model types are not visible from every module that
     * has a question about a column — {@code kbs-cli-application} declares no dependency on
     * {@code webfx-stack-orm-domainmodel}, and adding one to a WebFX-managed {@code module-info} to
     * carry four strings is the wrong trade. The alternative was the same fifteen-line conversion in
     * each front end, which is the drift this class exists to prevent.
     *
     * @param entity   the class, as DQL names it
     * @param table    its SQL table, which is what a column rule names
     * @param idColumn the SQL column holding the class's primary key, so a caller can tell the id
     *                 apart from the rest without a second lookup
     * @param field    the field, as DQL names it
     * @param column   its SQL column, or null for a field the model computes
     * @param computed whether the model computes it from an expression rather than storing it
     * @param foreign  the class this field points at, or null when it is not a foreign key. Selecting
     *                 a bare foreign key is not a plain column read: the compiler expands it into that
     *                 class's identifier fields, so the read can be refused by a rule naming none of
     *                 the columns in the statement
     */
    public record ColumnOfClass(String entity, String table, String idColumn, String field,
                                String column, boolean computed, String foreign) {

        /** The declaration key every column rule uses, or null when the field has no column. */
        public String key() {
            return table == null || column == null ? null : table + "." + column;
        }

        /** Whether this field is the class's own primary key. */
        public boolean isId() {
            return column != null && column.equals(idColumn);
        }

        /** Whether this field points at another class. */
        public boolean isForeignKey() {
            return foreign != null;
        }

        /** Whether this field is stored in a column, which is the only kind a column rule can name. */
        public boolean stored() {
            return table != null && column != null && !computed;
        }
    }

    /**
     * Every field of every class, flattened, in the order {@link #classes} gives and each class's own
     * field order within that.
     *
     * <p>Flat rather than nested because every caller so far groups it differently, and a list that
     * carries its class on each row can be grouped without being rebuilt.
     */
    public static List<ColumnOfClass> columnsOf(Object dataSourceId) {
        List<ColumnOfClass> columns = new java.util.ArrayList<>();
        for (DomainClass domainClass : classes(dataSourceId))
            columns.addAll(columnsOf(domainClass));
        return List.copyOf(columns);
    }

    /** The same for one class. */
    public static List<ColumnOfClass> columnsOf(DomainClass domainClass) {
        List<ColumnOfClass> columns = new java.util.ArrayList<>();
        for (DomainField field : domainClass.getFields())
            columns.add(new ColumnOfClass(domainClass.getName(), domainClass.getSqlTableName(),
                                          domainClass.getIdColumnName(), field.getName(),
                                          field.getSqlColumnName(),
                                          field.getExpressionDefinition() != null,
                                          field.getForeignClass() == null
                                          ? null : field.getForeignClass().getName()));
        return List.copyOf(columns);
    }

    /** One field as the four columns of {@link #FIELD_HEADERS}. */
    public static String[] describe(DomainField field) {
        return new String[]{
            field.getName(),
            field.getSqlColumnName() == null ? "" : field.getSqlColumnName(),
            typeName(field),
            field.getForeignClass() == null ? "" : field.getForeignClass().getName()};
    }

    /** A class's fields, in the model's own order, each as {@link #describe(DomainField)} gives it. */
    public static List<String[]> describeFields(DomainClass domainClass) {
        return domainClass.getFields().stream().map(DomainModelDescription::describe).toList();
    }

    /**
     * The field's type — {@code STRING}, {@code LOCAL_DATE}, {@code Price} — or {@code expr} for a field
     * the model computes, and never an exception.
     *
     * <h3>Why a computed field is not asked for its type</h3>
     *
     * <p>{@code DomainField.getType()} forwards to the field's expression whenever one is defined, and
     * that forward PARSES it on first touch. Some of those expressions no longer parse — the legacy
     * {@code listing_*} fields on {@code Document} reference {@code d}, a document alias that exists only
     * where they are used — and the parser does not fail quietly: it prints the statement and a full stack
     * trace per field. Describing {@code Document} that way produced <b>3,356 lines of stderr</b> for 67
     * fields, which is not a diagnostic, it is a flood.
     *
     * <p>So a field with an expression is never asked. It reports {@code expr}, which is the more useful
     * answer in any case: its column is blank because it has none, and what matters about it is that the
     * value is computed rather than stored. The parse is avoided, not silenced — nothing is swallowed and
     * no stream is redirected.
     *
     * <p>A {@link DerivedType} is named rather than reduced to its primitive, because {@code Price} (33
     * fields) and {@code Html} tell you something that {@code STRING} would not. The catch remains for a
     * stored field whose type is an anonymous {@link Types} lambda — one exists, and {@code String.valueOf}
     * on it prints {@code Types$$Lambda/0x...@33c7353a}, so an unrecognised shape is blank.
     */
    public static String typeName(DomainField field) {
        if (field.getExpressionDefinition() != null)
            return "expr";
        try {
            Type type = field.getType();
            if (type instanceof DerivedType derived)
                return derived.getName();
            PrimType prim = type == null ? null : Types.getPrimType(type);
            return prim == null ? "" : prim.name();
        } catch (RuntimeException e) {
            return "";
        }
    }
}
