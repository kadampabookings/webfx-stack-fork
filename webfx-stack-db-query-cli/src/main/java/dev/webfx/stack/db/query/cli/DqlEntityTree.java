package dev.webfx.stack.db.query.cli;

import dev.webfx.stack.orm.domainmodel.DomainField;
import dev.webfx.stack.orm.entity.Entity;
import dev.webfx.stack.orm.entity.EntityId;
import dev.webfx.stack.orm.entity.EntityList;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The answer as a graph: the entities a result was mapped into, walkable from its rows.
 *
 * <p><b>Nothing here reads from a server.</b> {@link DqlEntityTable} already rebuilds the whole object
 * graph in a store — the cells it draws ARE those objects, formatted — and this walks what is in that
 * store and nothing else. A field the query never loaded is absent, not blank: blank would say the
 * database holds nothing there, which is a different claim and usually a false one. A field that is
 * loaded and null IS shown, because the query asked and the answer was empty.
 *
 * <p><b>Why it lives here and not in the window.</b> The caller sees {@link Node} and never an entity
 * type, so a UI module that cannot read the ORM's packages can still draw the tree.
 *
 * @author Claude Code
 */
public final class DqlEntityTree {

    private DqlEntityTree() {}

    /** An entity written the way a person refers to one: its class, then its key. */
    /** Where the grid gets it too, so the two cannot drift. */
    private static String name(EntityId id) {
        return DqlEntityTable.name(id);
    }

    /**
     * One line per row of the answer, each opening onto the object that row's cells were drawn from.
     *
     * <p>Numbered like an array, in the order the server sent them. A row's line shows the entity's
     * class and key, because a row IS its identity and its fields are what hangs off that.
     */
    public static List<Node> rootsOf(DqlEntityTable.Table table) {
        List<Node> roots = new ArrayList<>();
        if (table == null || table.entities() == null)
            return roots;
        // WHAT THE STATEMENT NAMED, so everything else can be marked as having arrived unasked. The
        // headers are the select's own expressions written out, which is exactly the dotted form a
        // path takes below.
        Set<String> asked = new HashSet<>(Arrays.asList(table.headers()));
        EntityList<Entity> entities = table.entities();
        for (int row = 0; row < entities.size(); row++) {
            Entity entity = entities.get(row);
            // NAMED, not numbered. An index says where a row sits in this answer, which is the one
            // thing about it that means nothing outside this answer; its class and key are what it IS,
            // and they are what somebody reads out, writes down or searches for.
            roots.add(new Node(name(entity.getId()), "", entity, null, true, true, false, asked));
        }
        return roots;
    }

    /** One line of the tree: a row of the answer, or a field of an entity. */
    public static final class Node {

        private final String label;
        private final String path;
        private final Entity opensOnto;
        private final Object value;
        private final boolean asked;
        private final boolean row;
        private final boolean foreign;
        private final Set<String> askedPaths;
        private List<Node> children;

        private Node(String label, String path, Entity opensOnto, Object value, boolean asked,
                     boolean row, boolean foreign, Set<String> askedPaths) {
            this.row = row;
            this.foreign = foreign;
            this.label = label;
            this.path = path;
            this.opensOnto = opensOnto;
            this.value = value;
            this.asked = asked;
            this.askedPaths = askedPaths;
        }

        /** What the line is called: a field's name, or a row's index. */
        public String label() {
            return label;
        }

        /** The field's dotted path from the row entity — exactly how a statement would have named it. */
        public String path() {
            return path;
        }

        /**
         * Whether the statement NAMED this field.
         *
         * <p>A false here is the interesting case. The field was loaded anyway: with the foreign key a
         * join needs, or with the foreign class's display group — which is how fields nobody selected,
         * special-category ones included, reach a client that only asked for a name.
         */
        public boolean asked() {
            return asked;
        }

        /** Whether the line leads anywhere: an entity, holding at least one field the query loaded. */
        public boolean expandable() {
            if (opensOnto == null)
                return false;
            // ANSWERED WITHOUT BUILDING ANYTHING, so a caller can decide whether to draw an arrow
            // before it asks for children. An entity the mapper created merely to be the far end of a
            // link holds no loaded field, and an arrow onto nothing is a promise the tree cannot keep.
            for (DomainField field : opensOnto.getDomainClass().getFields())
                if (opensOnto.isFieldLoaded(field.getId()))
                    return true;
            return false;
        }

        /** What the line shows on its right: an entity by class and key, or the value as stored. */
        public String value() {
            // A ROW PREVIEWS ITSELF. Its name is already on the left, so repeating it here would be
            // the same fact twice; what the right-hand column can say instead is what is INSIDE the
            // object, which is the one thing a collapsed line otherwise hides. An object browser has
            // always done this, and for the same reason: without it, finding one row among twenty
            // means opening all twenty.
            // AN OBJECT IS ITS PREVIEW HERE AND ITS NAME THERE. What it is called belongs beside the
            // field that leads to it -- `country · Country 77` reads as one fact about this row --
            // and this column is then free to say only what is inside it.
            if (row || opensOnto != null)
                return summary();
            if (value == null)
                return "null";
            if (value instanceof EntityId id)
                return name(id);
            return String.valueOf(value);
        }

        /**
         * The fields of this object that hold something rather than point somewhere.
         *
         * <p>What a preview is made of, and DEPTH ONE BY CONSTRUCTION: leaving the foreign fields out
         * is what stops a preview from needing a preview, so a cyclic graph cannot be walked by the
         * act of drawing it.
         */
        public List<Node> scalars() {
            List<Node> scalars = new ArrayList<>();
            for (Node child : children())
                if (!child.foreign)
                    scalars.add(child);
            return scalars;
        }

        /**
         * This line's value as it reads INSIDE a preview: a string in quotes, anything else as it is.
         *
         * <p>Quoted because {@code name: France} and {@code name: 'France'} answer different questions
         * when the value is {@code 0}, {@code null} or empty -- and a preview is exactly where there is
         * no room to say which.
         */
        public String preview() {
            if (value instanceof String text)
                return "'" + text + "'";
            return value();
        }

        /**
         * The scalars a preview actually shows, cut where the preview is cut.
         *
         * <p>Exposed rather than kept inside {@link #value()} so that a caller drawing the preview in
         * colour and a caller reading it as text are working from THE SAME LIST. Two renderings with
         * two cutoffs would drift, and the one nobody looked at would be the wrong one.
         */
        public List<Node> previewed() {
            List<Node> shown = new ArrayList<>();
            int length = 0;
            for (Node scalar : scalars()) {
                // LONG ENOUGH TO RECOGNISE A ROW, no longer. A preview that runs past its column is
                // one nobody reads, and every field is a click away.
                if (length > 110)
                    break;
                shown.add(scalar);
                length += scalar.label().length() + scalar.preview().length() + 4;
            }
            return shown;
        }

        /** Whether the preview left something out. */
        public boolean previewTruncated() {
            return previewed().size() < scalars().size();
        }

        /** What this object holds, as one line, or empty where it holds nothing but links. */
        private String summary() {
            StringBuilder said = new StringBuilder();
            for (Node scalar : previewed()) {
                if (said.length() > 0)
                    said.append(", ");
                said.append(scalar.label()).append(": ").append(scalar.preview());
            }
            if (previewTruncated())
                said.append(said.length() > 0 ? ", …" : "…");
            return said.toString();
        }

        /** What this line points at, named by class and key, or empty where it points nowhere. */
        public String target() {
            return link() ? name(opensOnto.getId()) : "";
        }

        /** Whether this line points at another entity rather than holding a value of its own. */
        public boolean foreign() {
            return foreign;
        }

        /** Whether this line is one of the answer's rows rather than a field of one. */
        public boolean row() {
            return row;
        }

        /** Whether this line's value NAMES another entity, and should be read as one. */
        public boolean link() {
            return !row && opensOnto != null;
        }

        /**
         * Whether this line's value is a yes or a no.
         *
         * <p>The same question {@code DqlEntityTable.Value.isBoolean} answers for a cell, asked of a
         * line, so the grid and the graph can draw a flag alike. A caller that can only print keeps
         * using {@link #value()}, which still spells "true" or "false".
         *
         * <p>A null is NOT a no and does not answer true here: it has no value to be asked about, and
         * a box drawn for it would state something the row never said.
         */
        public boolean isBoolean() {
            return value instanceof Boolean;
        }

        /**
         * Whether this line holds a date on a calendar - no time of day, and no zone.
         *
         * <p>The same question {@link DqlEntityTable.Value#isDate} answers for a cell, so the graph and
         * the grid open the same editor on the same field: editing a date in one view and in the other
         * should not be two different acts.
         *
         * <p>Asked of the value, as {@link #isBoolean} is. A date column reaches a row through the
         * mapper, which converts it to the field's declared type - so this is a LocalDate even when the
         * server sent text. Measured, not assumed; DateCellCheck holds the fixture that stores it as
         * text. A null is not a date, for the reason given above: there is nothing here to be asked.
         */
        public boolean isDate() {
            return value instanceof java.time.LocalDate;
        }

        /** Whether this line's value is an empty answer rather than a value somebody stored. */
        public boolean empty() {
            return opensOnto == null && value == null;
        }

        /**
         * The fields under this line, built on first ask and kept.
         *
         * <p><b>Lazy for correctness, not for speed.</b> The graph a result leaves in the store can be
         * CYCLIC — a document's person's primary document is the document — so a tree built eagerly
         * would not finish building. Grown on demand it is finite at every moment and as deep as the
         * reader cares to go, which is how an object browser has always behaved.
         *
         * <p>Plain fields first, then the ones that lead somewhere; alphabetical within each.
         */
        public List<Node> children() {
            if (children != null)
                return children;
            children = new ArrayList<>();
            if (opensOnto == null)
                return children;
            List<DomainField> fields = new ArrayList<>(opensOnto.getDomainClass().getFields());
            // WHAT THIS ENTITY HOLDS FIRST, WHAT IT POINTS AT AFTER. A list that interleaves them
            // reads as one flat thing; split, the top of the list answers "what is this row" and the
            // bottom answers "what is it attached to", which are the two questions anybody opens a row
            // to ask. Alphabetical within each half, because the model hands its fields over in an
            // order that is neither declaration nor alphabet.
            fields.sort(Comparator.comparing((DomainField field) -> field.getForeignClass() == null ? 0 : 1)
                            .thenComparing(field -> field.getName().toLowerCase()));
            for (DomainField field : fields) {
                Object fieldId = field.getId();
                if (!opensOnto.isFieldLoaded(fieldId))
                    continue;
                Object fieldValue = opensOnto.getFieldValue(fieldId);
                // A foreign key is held as an EntityId, and the entity it names is in the SAME store --
                // the mapper put it there on the way in. Following a link is a lookup, never a query.
                Entity leadsTo = fieldValue instanceof EntityId foreign
                    ? opensOnto.getStore().getEntity(foreign) : null;
                String childPath = path.isEmpty() ? field.getName() : path + "." + field.getName();
                children.add(new Node(field.getName(), childPath, leadsTo, fieldValue,
                                      askedPaths.contains(childPath), false,
                                      field.getForeignClass() != null, askedPaths));
            }
            return children;
        }

    }
}
