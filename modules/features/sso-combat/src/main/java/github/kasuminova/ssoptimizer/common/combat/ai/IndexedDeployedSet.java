package github.kasuminova.ssoptimizer.common.combat.ai;

import com.fs.starfarer.combat.CombatFleetManager;
import com.fs.starfarer.combat.ai.FighterWing;
import com.fs.starfarer.combat.entities.Ship;
import org.jspecify.annotations.Nullable;

import java.util.AbstractSet;
import java.util.Iterator;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 基于弱一致并发集合的已部署成员集合，同步维护 {@code Ship -> DeployedFleetMember}
 * 与 {@code FighterWing -> DeployedFleetMember} 的 O(1) 反向索引。
 */
public final class IndexedDeployedSet extends AbstractSet<CombatFleetManager.DeployedFleetMember> {

    private final Set<CombatFleetManager.DeployedFleetMember> backing;

    private final ConcurrentHashMap<Ship, CombatFleetManager.DeployedFleetMember>        shipIndex;
    private final ConcurrentHashMap<FighterWing, CombatFleetManager.DeployedFleetMember> wingIndex;

    public IndexedDeployedSet(final int initialCapacity) {
        this.backing = ConcurrentHashMap.newKeySet(initialCapacity);
        this.shipIndex = new ConcurrentHashMap<>(initialCapacity);
        this.wingIndex = new ConcurrentHashMap<>(Math.max(8, initialCapacity / 2));
    }

    public CombatFleetManager.@Nullable DeployedFleetMember findByShip(final @Nullable Ship ship) {
        if (ship == null) {
            return null;
        }
        final CombatFleetManager.DeployedFleetMember direct = shipIndex.get(ship);
        if (direct != null) {
            return direct;
        }
        final FighterWing wing = ship.getWing();
        return wing != null ? wingIndex.get(wing) : null;
    }

    private void indexMember(final CombatFleetManager.DeployedFleetMember member) {
        final Ship ship = member.getShipIfShip();
        if (ship != null) {
            shipIndex.put(ship, member);
        }
        final FighterWing wing = member.getWingIfFighter();
        if (wing != null) {
            wingIndex.put(wing, member);
        }
    }

    private void unindexMember(final CombatFleetManager.DeployedFleetMember member) {
        final Ship ship = member.getShipIfShip();
        if (ship != null) {
            shipIndex.remove(ship, member);
        }
        final FighterWing wing = member.getWingIfFighter();
        if (wing != null) {
            wingIndex.remove(wing, member);
        }
    }

    @Override
    public boolean add(final CombatFleetManager.@Nullable DeployedFleetMember member) {
        if (member == null) {
            return false;
        }
        final boolean added = backing.add(member);
        if (added) {
            indexMember(member);
        }
        return added;
    }

    @Override
    public boolean remove(final @Nullable Object obj) {
        if (obj == null) {
            return false;
        }
        final boolean removed = backing.remove(obj);
        if (removed && obj instanceof CombatFleetManager.DeployedFleetMember member) {
            unindexMember(member);
        }
        return removed;
    }

    @Override
    public boolean contains(final @Nullable Object obj) {
        return obj != null && backing.contains(obj);
    }

    @Override
    public void clear() {
        backing.clear();
        shipIndex.clear();
        wingIndex.clear();
    }

    @Override
    public int size() {
        return backing.size();
    }

    @Override
    public Iterator<CombatFleetManager.DeployedFleetMember> iterator() {
        final Iterator<CombatFleetManager.DeployedFleetMember> delegate = backing.iterator();
        return new Iterator<>() {

            private CombatFleetManager.@Nullable DeployedFleetMember lastReturned;

            @Override
            public boolean hasNext() {
                return delegate.hasNext();
            }

            @Override
            public CombatFleetManager.DeployedFleetMember next() {
                final CombatFleetManager.DeployedFleetMember next = delegate.next();
                lastReturned = next;
                return next;
            }

            @Override
            public void remove() {
                delegate.remove();
                if (lastReturned != null) {
                    unindexMember(lastReturned);
                    lastReturned = null;
                }
            }

        };
    }

}
