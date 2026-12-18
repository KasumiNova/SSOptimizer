package github.kasuminova.ssoptimizer.common.save.xstream;

import com.thoughtworks.xstream.converters.SingleValueConverter;
import com.thoughtworks.xstream.core.util.Primitives;

import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 单个目标类型的反序列化计划表，聚合属性计划、元素计划与唯一字段槽位编号（用于位掩码判重）。
 */
public final class XStreamClassUnmarshalPlan {
    public static final class AttrPlan {
        public static final AttrPlan SKIP = new AttrPlan(null, null, null, -1, null, null);

        public final String attrName;
        public final Field field;
        public final VarHandle writableVarHandle;
        public final byte valueKind;
        public final Class<?> targetBoxedType;
        public final SingleValueConverter converter;
        public final int fieldSlot;
        public final boolean standardFastAttr;

        private AttrPlan(final String attrName,
                         final Field field,
                         final SingleValueConverter converter,
                         final int fieldSlot,
                         final VarHandle writableVarHandle,
                         final Class<?> targetBoxedType) {
            this.attrName = attrName;
            this.field = field;
            this.converter = converter;
            this.fieldSlot = fieldSlot;
            this.writableVarHandle = writableVarHandle;
            this.targetBoxedType = targetBoxedType;
            this.valueKind = field != null ? XStreamMarshalPlan.classifyFieldType(field.getType()) : XStreamMarshalPlan.KIND_OBJECT;
            this.standardFastAttr = writableVarHandle != null
                    && XStreamMarshalPlan.isStandardSingleValueConverter(this.valueKind, converter);
        }

        public static AttrPlan of(final String attrName,
                                  final Field field,
                                  final SingleValueConverter converter,
                                  final int fieldSlot) {
            final int mods = field.getModifiers();
            final VarHandle vh = (!Modifier.isFinal(mods) && !Modifier.isStatic(mods))
                    ? XStreamFieldAccessHelper.resolveVarHandleOrNull(field)
                    : null;
            final Class<?> type = field.getType();
            final Class<?> targetBoxed = type.isPrimitive() ? Primitives.box(type) : type;
            return new AttrPlan(attrName, field, converter, fieldSlot, vh, targetBoxed);
        }

        public boolean isSkip() {
            return field == null;
        }
    }

    private final ConcurrentHashMap<String, XStreamUnmarshalPlan> elemPlans = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, AttrPlan> attrPlans = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Field, Integer> fieldSlots = new ConcurrentHashMap<>();
    private final AtomicInteger nextSlot = new AtomicInteger(0);

    public XStreamUnmarshalPlan getElemPlan(final String nodeName) {
        return elemPlans.get(nodeName);
    }

    public XStreamUnmarshalPlan putElemPlanIfAbsent(final String nodeName, final XStreamUnmarshalPlan plan) {
        final XStreamUnmarshalPlan existing = elemPlans.putIfAbsent(nodeName, plan);
        return existing != null ? existing : plan;
    }

    public AttrPlan getAttrPlan(final String attrAlias) {
        return attrPlans.get(attrAlias);
    }

    public AttrPlan putAttrPlanIfAbsent(final String attrAlias, final AttrPlan plan) {
        final AttrPlan existing = attrPlans.putIfAbsent(attrAlias, plan);
        return existing != null ? existing : plan;
    }

    public int slotForField(final Field field) {
        final Integer existing = fieldSlots.get(field);
        if (existing != null) {
            return existing;
        }
        final int assigned = nextSlot.getAndIncrement();
        final Integer race = fieldSlots.putIfAbsent(field, assigned);
        return race != null ? race : assigned;
    }
}
