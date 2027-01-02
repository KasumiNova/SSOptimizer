package github.kasuminova.ssoptimizer.mixin.combat;

import com.fs.util.container.repo.Classifier;
import com.fs.util.container.repo.FastIterationClassifier;
import com.fs.util.container.repo.IdProvider;
import com.fs.util.container.repo.ObjectRepository;
import github.kasuminova.ssoptimizer.common.combat.BatchRemovable;
import github.kasuminova.ssoptimizer.common.combat.ObjectRepositoryBatchCompactor;
import github.kasuminova.ssoptimizer.common.combat.repo.ClassSlotRegistry;
import github.kasuminova.ssoptimizer.common.combat.repo.ClassSlotRegistry.ClassSlotInfo;
import github.kasuminova.ssoptimizer.common.combat.repo.FlatObjectHashSet;
import github.kasuminova.ssoptimizer.common.combat.repo.ObjectRepositoryState;
import github.kasuminova.ssoptimizer.common.combat.repo.PagedClassListTable;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/**
 * 替换 {@code ObjectRepository} 的分类查找、成员集合与列表存储为无锁分页槽位表与开放定址集合，
 * 同时整合可重入批量移除保序压缩能力。新增加速字段均为 {@code transient} 且支持懒初始化，
 * 以保持 XStream 存档读写兼容原版格式。
 */
@Mixin(targets = GameClassNames.OBJECT_REPOSITORY_DOTTED, remap = false)
public abstract class ObjectRepositoryOptMixin implements BatchRemovable {

    @Shadow
    @SuppressWarnings("rawtypes")
    protected Map lists;

    @Shadow
    @SuppressWarnings("rawtypes")
    protected Map maps;

    @Shadow
    protected Classifier classifier;

    @Shadow
    protected int nextId;

    @Shadow
    private HashSet<Object> forFastContains;

    @Shadow
    private ObjectRepository.ObjectRepositoryListener listener;

    @Shadow
    private @Nullable List<Object> saved;

    @Shadow
    protected abstract int getNextId();

    @Unique
    private transient volatile @Nullable ObjectRepositoryState ssoptimizer$repoState;

    @Overwrite(remap = false)
    @SuppressWarnings("rawtypes")
    public List getList(final @Nullable Class cls) {
        final ObjectRepositoryState state = this.ssoptimizer$ensureState();
        final ArrayList<Object> list = cls == null
                ? this.ssoptimizer$ensureNullClassList(state)
                : this.ssoptimizer$ensureListTable(state).getOrCreate(cls);
        final ObjectRepositoryBatchCompactor compactor = state.compactor;
        if (compactor != null) {
            compactor.compactIfDirty(list);
        }
        return list;
    }

    /**
     * 0.985 新增方法，0.98a 中不存在；被调用时将当前成员同步至原版 HashSet 返回。
     */
    @Inject(
            method = "getForFastContains()Ljava/util/HashSet;",
            at = @At("HEAD"),
            cancellable = true,
            require = 0,
            remap = false
    )
    private void ssoptimizer$syncForFastContains(final CallbackInfoReturnable<HashSet<Object>> cir) {
        HashSet<Object> target = this.forFastContains;
        if (target == null) {
            target = new HashSet<>();
            this.forFastContains = target;
        } else {
            target.clear();
        }
        final ObjectRepositoryState state = this.ssoptimizer$repoState;
        final FlatObjectHashSet present = state != null ? state.present : null;
        if (present != null) {
            present.copyInto(target);
        }
        cir.setReturnValue(target);
    }

    @Overwrite(remap = false)
    @SuppressWarnings({"rawtypes", "unchecked"})
    public Map getMap(final @Nullable Class cls) {
        final Map<@Nullable Object, Map<Integer, Object>> idMaps = this.ssoptimizer$ensureMaps();
        Map<Integer, Object> map = idMaps.get(cls);
        if (map == null) {
            map = new HashMap<>();
            idMaps.put(cls, map);
        }
        return map;
    }

    @Overwrite(remap = false)
    public boolean contains(final @Nullable Object obj) {
        final ObjectRepositoryState state = this.ssoptimizer$repoState;
        final FlatObjectHashSet present = state != null ? state.present : null;
        return present != null && present.contains(obj);
    }

    @Overwrite(remap = false)
    public int size() {
        if (!this.ssoptimizer$usesDefaultClassifier()) {
            return this.getList(Object.class).size();
        }
        final ObjectRepositoryState state = this.ssoptimizer$repoState;
        final FlatObjectHashSet present = state != null ? state.present : null;
        return present == null ? 0 : present.size();
    }

    @Overwrite(remap = false)
    public boolean isEmpty() {
        return this.size() == 0;
    }

    @Overwrite(remap = false)
    public boolean add(final Object obj) {
        if (obj == null) {
            throw new NullPointerException("Cannot add null object to ObjectRepository");
        }
        final ObjectRepositoryState state = this.ssoptimizer$ensureState();
        final ObjectRepositoryBatchCompactor compactor = state.compactor;
        if (compactor != null) {
            compactor.beforeAdd(obj);
        }

        final FlatObjectHashSet present = this.ssoptimizer$ensurePresent(state);
        if (this.ssoptimizer$usesDefaultClassifier()) {
            if (!present.add(obj)) {
                return false;
            }
            this.ssoptimizer$addWithDefaultClassifier(state, obj);
        } else {
            if (present.contains(obj)) {
                return false;
            }
            final Collection<?> classified = this.classifier.classify(obj);
            if (classified == null) {
                return false;
            }
            present.add(obj);
            this.ssoptimizer$addWithCustomClassifier(state, obj, classified);
        }

        final ObjectRepository.ObjectRepositoryListener currentListener = this.listener;
        if (currentListener != null) {
            currentListener.objectAdded(obj);
        }
        return true;
    }

    @Overwrite(remap = false)
    public boolean remove(final @Nullable Object obj) {
        if (obj == null) {
            return false;
        }
        final ObjectRepositoryState state = this.ssoptimizer$repoState;
        if (state == null) {
            return false;
        }
        final FlatObjectHashSet present = state.present;
        if (present == null || !present.remove(obj)) {
            return false;
        }

        final ObjectRepositoryBatchCompactor compactor = state.compactor;
        final boolean batchActive = compactor != null && compactor.isBatchActive();
        final PagedClassListTable table = state.listTable;

        if (this.ssoptimizer$usesDefaultClassifier()) {
            this.ssoptimizer$removeWithDefaultClassifier(obj, table, compactor, batchActive);
        } else {
            final Collection<?> classified = this.classifier.classify(obj);
            if (classified == null) {
                return false;
            }
            this.ssoptimizer$removeWithCustomClassifier(state, obj, classified, table, compactor, batchActive);
        }

        final ObjectRepository.ObjectRepositoryListener currentListener = this.listener;
        if (currentListener != null) {
            currentListener.objectRemoved(obj);
        }
        return true;
    }

    @Overwrite(remap = false)
    public void clear() {
        final ObjectRepositoryState state = this.ssoptimizer$repoState;
        if (state != null) {
            final ObjectRepositoryBatchCompactor compactor = state.compactor;
            if (compactor != null) {
                compactor.onClear();
            }
            final FlatObjectHashSet present = state.present;
            if (present != null) {
                present.clear();
            }
            final PagedClassListTable table = state.listTable;
            if (table != null) {
                table.clear();
            }
            state.nullClassList = null;
        }
        if (this.maps != null) {
            this.maps.clear();
        }
        this.nextId = 0;
    }

    @Overwrite(remap = false)
    Object readResolve() {
        this.ssoptimizer$repoState = null;

        final List<Object> restored = this.saved;
        if (restored != null) {
            this.classifier = new FastIterationClassifier();
            this.lists = new HashMap<>();
            this.maps = new HashMap<>();
            final int count = restored.size();
            if (count > 0) {
                final ObjectRepositoryState state = new ObjectRepositoryState();
                state.present = new FlatObjectHashSet(count);
                state.listTable = new PagedClassListTable();
                this.ssoptimizer$repoState = state;
                for (int i = 0; i < count; i++) {
                    this.add(restored.get(i));
                }
            }
            this.saved = null;
        }
        return this;
    }

    @Override
    public void ssoptimizer$beginBatchRemove() {
        final ObjectRepositoryState state = this.ssoptimizer$ensureState();
        ObjectRepositoryBatchCompactor compactor = state.compactor;
        if (compactor == null) {
            compactor = new ObjectRepositoryBatchCompactor();
            state.compactor = compactor;
        }
        compactor.beginBatchRemove();
    }

    @Override
    public void ssoptimizer$endBatchRemove() {
        final ObjectRepositoryState state = this.ssoptimizer$repoState;
        final ObjectRepositoryBatchCompactor compactor = state != null ? state.compactor : null;
        if (compactor != null) {
            compactor.endBatchRemove();
        }
    }

    @Unique
    private boolean ssoptimizer$usesDefaultClassifier() {
        final Classifier current = this.classifier;
        return current == null || current.getClass() == FastIterationClassifier.class;
    }

    @Unique
    private ObjectRepositoryState ssoptimizer$ensureState() {
        ObjectRepositoryState state = this.ssoptimizer$repoState;
        if (state == null) {
            state = this.ssoptimizer$initState();
        }
        return state;
    }

    // 多个工作线程可能同时首次查询空仓库的 getList，需同步保证共享同一状态实例。
    @Unique
    private synchronized ObjectRepositoryState ssoptimizer$initState() {
        ObjectRepositoryState state = this.ssoptimizer$repoState;
        if (state == null) {
            state = new ObjectRepositoryState();
            this.ssoptimizer$repoState = state;
        }
        return state;
    }

    @Unique
    private FlatObjectHashSet ssoptimizer$ensurePresent(final ObjectRepositoryState state) {
        FlatObjectHashSet present = state.present;
        if (present == null) {
            present = new FlatObjectHashSet();
            state.present = present;
        }
        return present;
    }

    @Unique
    private PagedClassListTable ssoptimizer$ensureListTable(final ObjectRepositoryState state) {
        PagedClassListTable table = state.listTable;
        if (table == null) {
            table = this.ssoptimizer$initListTable(state);
        }
        return table;
    }

    // 多个工作线程可能同时首次查询空仓库的 getList，需同步保证共享同一分页表实例。
    @Unique
    private synchronized PagedClassListTable ssoptimizer$initListTable(final ObjectRepositoryState state) {
        PagedClassListTable table = state.listTable;
        if (table == null) {
            table = new PagedClassListTable();
            state.listTable = table;
        }
        return table;
    }

    @Unique
    private ArrayList<Object> ssoptimizer$ensureNullClassList(final ObjectRepositoryState state) {
        ArrayList<Object> list = state.nullClassList;
        if (list == null) {
            synchronized (this) {
                list = state.nullClassList;
                if (list == null) {
                    list = new ArrayList<>();
                    state.nullClassList = list;
                }
            }
        }
        return list;
    }

    @Unique
    @SuppressWarnings("unchecked")
    private Map<@Nullable Object, Map<Integer, Object>> ssoptimizer$ensureMaps() {
        Map<@Nullable Object, Map<Integer, Object>> idMaps = this.maps;
        if (idMaps == null) {
            idMaps = new HashMap<>();
            this.maps = idMaps;
        }
        return idMaps;
    }

    @Unique
    private void ssoptimizer$addWithDefaultClassifier(final ObjectRepositoryState state, final Object obj) {
        final PagedClassListTable table = this.ssoptimizer$ensureListTable(state);
        final ClassSlotInfo info = ClassSlotRegistry.infoOf(obj.getClass());
        final int[] slots = info.hierarchySlots();

        if (obj instanceof IdProvider provider) {
            final int idValue = this.getNextId();
            final Integer boxedId = Integer.valueOf(idValue);
            provider.setId(idValue);
            final Map<@Nullable Object, Map<Integer, Object>> idMaps = this.ssoptimizer$ensureMaps();
            final Class<?>[] classes = info.hierarchy();
            for (int i = 0; i < slots.length; i++) {
                ssoptimizer$putIdMapping(idMaps, classes[i], boxedId, obj);
                table.getOrCreateBySlot(slots[i]).add(obj);
            }
            return;
        }

        for (int i = 0; i < slots.length; i++) {
            table.getOrCreateBySlot(slots[i]).add(obj);
        }
    }

    @Unique
    private void ssoptimizer$addWithCustomClassifier(final ObjectRepositoryState state,
                                                     final Object obj,
                                                     final Collection<?> classified) {
        final PagedClassListTable table = this.ssoptimizer$ensureListTable(state);
        final Integer boxedId;
        final Map<@Nullable Object, Map<Integer, Object>> idMaps;
        if (obj instanceof IdProvider provider) {
            final int idValue = this.getNextId();
            boxedId = Integer.valueOf(idValue);
            provider.setId(idValue);
            idMaps = this.ssoptimizer$ensureMaps();
        } else {
            boxedId = null;
            idMaps = null;
        }

        for (final Object key : classified) {
            if (idMaps != null && boxedId != null) {
                ssoptimizer$putIdMapping(idMaps, key, boxedId, obj);
            }
            if (key == null) {
                this.ssoptimizer$ensureNullClassList(state).add(obj);
            } else if (key instanceof Class<?> cls) {
                table.getOrCreateBySlot(ClassSlotRegistry.slotOf(cls)).add(obj);
            }
        }
    }

    @Unique
    @SuppressWarnings("unchecked")
    private void ssoptimizer$removeWithDefaultClassifier(final Object obj,
                                                         final @Nullable PagedClassListTable table,
                                                         final @Nullable ObjectRepositoryBatchCompactor compactor,
                                                         final boolean batchActive) {
        final ClassSlotInfo info = ClassSlotRegistry.infoOf(obj.getClass());
        final int[] slots = info.hierarchySlots();

        if (obj instanceof IdProvider provider) {
            final Map<@Nullable Object, Map<Integer, Object>> idMaps = this.maps;
            final Integer boxedId = idMaps != null ? Integer.valueOf(provider.getId()) : null;
            final Class<?>[] classes = info.hierarchy();
            for (int i = 0; i < slots.length; i++) {
                if (idMaps != null && boxedId != null) {
                    final Map<Integer, Object> map = idMaps.get(classes[i]);
                    if (map != null) {
                        map.remove(boxedId);
                    }
                }
                if (table != null) {
                    ssoptimizer$removeFromSlot(table, slots[i], obj, compactor, batchActive);
                }
            }
            return;
        }

        if (table == null) {
            return;
        }
        for (int i = 0; i < slots.length; i++) {
            ssoptimizer$removeFromSlot(table, slots[i], obj, compactor, batchActive);
        }
    }

    @Unique
    @SuppressWarnings("unchecked")
    private void ssoptimizer$removeWithCustomClassifier(final ObjectRepositoryState state,
                                                        final Object obj,
                                                        final Collection<?> classified,
                                                        final @Nullable PagedClassListTable table,
                                                        final @Nullable ObjectRepositoryBatchCompactor compactor,
                                                        final boolean batchActive) {
        final Map<@Nullable Object, Map<Integer, Object>> idMaps = this.maps;
        final Integer boxedId = (obj instanceof IdProvider provider && idMaps != null)
                ? Integer.valueOf(provider.getId())
                : null;

        for (final Object key : classified) {
            if (boxedId != null && idMaps != null) {
                final Map<Integer, Object> map = idMaps.get(key);
                if (map != null) {
                    map.remove(boxedId);
                }
            }
            if (key == null) {
                final ArrayList<Object> nullList = state.nullClassList;
                if (nullList != null) {
                    if (batchActive && compactor != null) {
                        compactor.deferRemove(nullList, obj);
                    } else {
                        nullList.remove(obj);
                    }
                }
            } else if (table != null && key instanceof Class<?> cls) {
                ssoptimizer$removeFromSlot(table, ClassSlotRegistry.slotOf(cls), obj, compactor, batchActive);
            }
        }
    }

    @Unique
    private static void ssoptimizer$putIdMapping(final Map<@Nullable Object, Map<Integer, Object>> idMaps,
                                                 final @Nullable Object key,
                                                 final Integer boxedId,
                                                 final Object obj) {
        Map<Integer, Object> map = idMaps.get(key);
        if (map == null) {
            map = new HashMap<>();
            idMaps.put(key, map);
        }
        map.put(boxedId, obj);
    }

    @Unique
    private static void ssoptimizer$removeFromSlot(final PagedClassListTable table,
                                                   final int slotId,
                                                   final Object obj,
                                                   final @Nullable ObjectRepositoryBatchCompactor compactor,
                                                   final boolean batchActive) {
        final ArrayList<Object> list = table.getIfPresent(slotId);
        if (list == null) {
            return;
        }
        if (batchActive && compactor != null) {
            compactor.deferRemove(list, obj);
        } else {
            list.remove(obj);
        }
    }

}
