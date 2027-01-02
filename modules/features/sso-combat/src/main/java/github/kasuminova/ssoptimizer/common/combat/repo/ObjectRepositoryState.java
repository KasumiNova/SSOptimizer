package github.kasuminova.ssoptimizer.common.combat.repo;

import github.kasuminova.ssoptimizer.common.combat.ObjectRepositoryBatchCompactor;

import java.util.ArrayList;

public final class ObjectRepositoryState {

    public FlatObjectHashSet present;

    public volatile PagedClassListTable listTable;
    public volatile ArrayList<Object>   nullClassList;

    public volatile ObjectRepositoryBatchCompactor compactor;

}
