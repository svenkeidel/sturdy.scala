package sturdy.language.bytecode.programs;

// Programs whose results the object-sensitive analysis knows more precisely than the context-insensitive one
// (ObjectSensitivityTest, analyses.AbstractInterpreter.ObjectSensitivity)
public class ObjectSensitivityTargets {
    static class A {}
    static class B {}

    static class Id {
        Object id(Object x) { return x; }
    }

    static class Holder {
        Object value;
        void set(Object o) { value = o; }
        Object get() { return value; }
    }

    // the holder of each wrapper is allocated at the same site (in the constructor of Wrapper)
    static class Wrapper {
        Holder holder = new Holder();
        void put(Object o) { holder.set(o); }
        Object take() { return holder.get(); }
    }

    // the invocations of id on the two receivers are distinguished with 1-object sensitivity
    static Object identity() {
        Id i1 = new Id();
        Id i2 = new Id();
        i2.id(new B());
        return i1.id(new A());
    }

    // the holders of the two wrappers are distinguished with heap cloning (2-object sensitivity with a 1-object heap)
    static Object wrapped() {
        Wrapper w1 = new Wrapper();
        Wrapper w2 = new Wrapper();
        w2.put(new B());
        w1.put(new A());
        return w1.take();
    }
}
