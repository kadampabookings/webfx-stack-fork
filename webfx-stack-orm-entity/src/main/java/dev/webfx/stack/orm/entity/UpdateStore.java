package dev.webfx.stack.orm.entity;

import dev.webfx.platform.async.Batch;
import dev.webfx.platform.async.Future;
import dev.webfx.stack.db.datascope.DataScope;
import dev.webfx.stack.db.submit.SubmitArgument;
import dev.webfx.stack.orm.datasourcemodel.service.DataSourceModelService;
import dev.webfx.stack.orm.domainmodel.DataSourceModel;
import dev.webfx.stack.orm.entity.impl.DynamicEntity;
import dev.webfx.stack.orm.entity.impl.UpdateStoreImpl;
import dev.webfx.stack.orm.entity.result.EntityChanges;

/**
 * @author Bruno Salmon
 */
public interface UpdateStore extends EntityStore {

    default <E extends Entity> E insertEntity(Object domainClassId) {
        return insertEntity(domainClassId, null);
    }

    default <E extends Entity> E insertEntity(Object domainClassId, Object primaryKey) {
        return insertEntity(getEntityId(domainClassId, primaryKey));
    }

    <E extends Entity> E insertEntity(EntityId entityId);

    default <E extends Entity> E updateEntity(E entity) {
        if (entity == null)
            return null;
        E updatedEntity = updateEntity(entity.getId());
        if (updatedEntity instanceof DynamicEntity && entity != updatedEntity) {
            DynamicEntity dynamicEntity = (DynamicEntity) updatedEntity;
            dynamicEntity.setUnderlyingEntity(entity);
        }
        return updatedEntity;
    }

    <E extends Entity> E updateEntity(EntityId entityId);

    default <E extends Entity> E updateEntity(Object domainClassId, Object primaryKey) {
        return updateEntity(getEntityId(domainClassId, primaryKey));
    }

    default void deleteEntity(Entity entity) {
        if (entity != null)
            deleteEntity(entity.getId());
    }

    void deleteEntity(EntityId entityId);

    default void deleteEntity(Object domainClassId, Object primaryKey) {
        deleteEntity(getEntityId(domainClassId, primaryKey));
    }

    EntityChanges getEntityChanges();

    boolean hasChanges();

    void cancelChanges();

    void markChangesAsCommitted();

    void setSubmitScope(DataScope submitScope);

    default Future<SubmitChangesResult> submitChanges(SubmitArgument... initialSubmits) {
        return submitChanges(SubmitArgument.STANDARD_PRIORITY, initialSubmits);
    }

    /**
     * Submit the pending changes with the given execution priority on the server's submit queue.
     * Higher priority = sooner execution; {@link SubmitArgument#STANDARD_PRIORITY} is the default.
     * The priority applies to the generated insert/update/delete statements only — any pre-built
     * {@code initialSubmits} keep their own priority.
     */
    Future<SubmitChangesResult> submitChanges(int priority, SubmitArgument... initialSubmits);

    /**
     * The statements {@link #submitChanges} would send, without sending them.
     *
     * <p><b>Built by the call that builds the submit's own batch, with the same arguments</b>, which is
     * the whole point of it being here rather than in the caller. A preview assembled separately would
     * be a second implementation of what the server is about to be told, and the one failure a preview
     * must not have is disagreeing with what follows it — a reader who approves what they were shown
     * has approved nothing if something else goes.
     *
     * <p>Generating twice is deliberate and safe: generation reads the pending changes and writes
     * nothing back. A preview whose result was kept and submitted later would be the other way to get
     * this wrong, since the changes can move between the two moments.
     *
     * @param priority       as {@link #submitChanges(int, SubmitArgument...)}
     * @param initialSubmits as {@link #submitChanges(int, SubmitArgument...)}
     * @return the batch, in the order it would be executed
     */
    Batch<SubmitArgument> generateSubmitBatch(int priority, SubmitArgument... initialSubmits);

    /** The statements {@link #submitChanges} would send, at standard priority. */
    default Batch<SubmitArgument> generateSubmitBatch(SubmitArgument... initialSubmits) {
        return generateSubmitBatch(SubmitArgument.STANDARD_PRIORITY, initialSubmits);
    }

    // Factory

    static UpdateStore create(DataSourceModel dataSourceModel) {
        return new UpdateStoreImpl(dataSourceModel);
    }

    static UpdateStore create() {
        return create(DataSourceModelService.getDefaultDataSourceModel());
    }

    static UpdateStore createAbove(EntityStore underlyingStore) {
        return new UpdateStoreImpl(underlyingStore);
    }
}