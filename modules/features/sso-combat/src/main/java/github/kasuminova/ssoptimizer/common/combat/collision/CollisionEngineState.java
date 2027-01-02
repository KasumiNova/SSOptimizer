package github.kasuminova.ssoptimizer.common.combat.collision;

import com.fs.starfarer.combat.CollisionEntity;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.jspecify.annotations.Nullable;
import org.lwjgl.util.vector.Vector2f;

public final class CollisionEngineState {

    public final CollisionHandlerTable handlerTable = new CollisionHandlerTable();

    public final ObjectArrayList<CollisionEntity> shieldShips   = new ObjectArrayList<>(64);
    public final ObjectArrayList<CollisionEntity> otherEntities = new ObjectArrayList<>(128);
    public final ObjectArrayList<CollisionEntity> projectiles   = new ObjectArrayList<>(256);

    public @Nullable CollisionEntity[] orderedEntities = new @Nullable CollisionEntity[256];

    public int orderedCount;

    public final ObjectArrayList<Object> beamCandidates = new ObjectArrayList<>(64);

    public final IntArrayList candidateIndices = new IntArrayList(64);

    public final CollisionBroadPhaseSap sap = new CollisionBroadPhaseSap();

    public boolean sapActive;

    public final Vector2f nearPoint = new Vector2f();
    public final Vector2f hitProbe  = new Vector2f();

}
