package github.kasuminova.ssoptimizer.common.combat.repo;

import github.kasuminova.ssoptimizer.common.combat.ObjectRepositoryBatchCompactor;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;

public final class ObjectRepositoryState {

    public @Nullable FlatObjectHashSet present;

    public volatile @Nullable PagedClassListTable listTable;
    public volatile @Nullable ArrayList<Object>   nullClassList;

    public volatile @Nullable ObjectRepositoryBatchCompactor compactor;

}
