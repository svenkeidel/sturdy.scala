package sturdy.language.bytecode.programs;

import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

// the most common operations of the reflection API: class lookup, member lookup, method invocation, instantiation,
// field access and reflective array access
public class Reflection {
    public interface Greeter {
        String greet(String name);
        default String twice(String name) { return greet(name) + greet(name); }
    }

    public static class Animal implements Greeter {
        public static int created = 0;
        public static final String KIND = "animal";
        public String name;
        protected int legs;
        private long secret = 42L;

        public Animal() { this("unnamed", 4); }
        public Animal(String name, int legs) { this.name = name; this.legs = legs; created++; }
        private Animal(String name) { this(name, 0); }

        public String greet(String other) { return name + " greets " + other; }
        public int getLegs() { return legs; }
        public static int add(int a, int b) { return a + b; }
        public static long mul(long a, double b) { return (long) (a * b); }
        private String hidden() { return "hidden " + name; }
        public void fail(String message) { throw new IllegalStateException(message); }
        public String toString() { return "Animal(" + name + ", " + legs + ")"; }
    }

    public static class Dog extends Animal {
        public boolean good = true;
        public Dog() { super("dog", 4); }
        @Override public String greet(String other) { return "Woof " + other; }
        public String fetch(Object thing) { return "fetched " + thing; }
    }

    public static abstract class Shape {
        public abstract double area();
    }

    static class Lazy {
        static { System.out.println("Lazy initialized"); }
        public static int value = 7;
    }

    static String names(Method[] methods) {
        List<String> names = new ArrayList<>();
        for (Method m : methods) if (!m.isSynthetic()) names.add(m.getName());
        names.sort(Comparator.naturalOrder());
        return names.toString();
    }

    static String names(Field[] fields) {
        List<String> names = new ArrayList<>();
        for (Field f : fields) if (!f.isSynthetic()) names.add(f.getName());
        names.sort(Comparator.naturalOrder());
        return names.toString();
    }

    static String exception(Throwable t) {
        return t.getClass().getSimpleName() + (t.getMessage() != null ? ": " + t.getMessage() : "");
    }

    static void classes() throws Exception {
        String prefix = "sturdy.language.bytecode.programs.Reflection$";
        Class<?> animal = Class.forName(prefix + "Animal");
        System.out.println(animal == Animal.class);
        System.out.println(animal.getName() + " " + animal.getSimpleName());
        System.out.println(Class.forName("java.lang.String") == String.class);
        System.out.println(Class.forName("[I") == int[].class);
        System.out.println(Class.forName("[Ljava.lang.String;").getComponentType() == String.class);
        System.out.println(Class.forName("[[D").getSimpleName());
        try {
            Class.forName("does.not.Exist");
        } catch (ClassNotFoundException e) {
            System.out.println(exception(e));
        }
        try {
            Class.forName(null);
        } catch (NullPointerException e) {
            System.out.println("NPE");
        }
        // forName initializes the class, unless asked not to
        Class<?> lazy = Class.forName(prefix + "Lazy", false, Reflection.class.getClassLoader());
        System.out.println("loaded " + lazy.getSimpleName());
        Class.forName(prefix + "Lazy");
        System.out.println(Dog.class.getSuperclass() == Animal.class);
        System.out.println(Arrays.toString(Animal.class.getInterfaces()));
        System.out.println(Greeter.class.isInterface() + " " + Dog.class.isInterface());
        System.out.println(Animal.class.isAssignableFrom(Dog.class) + " " + Dog.class.isAssignableFrom(Animal.class));
        System.out.println(Greeter.class.isInstance(new Dog()) + " " + Dog.class.isInstance(new Animal()));
        Object o = new Dog();
        System.out.println(Animal.class.cast(o).getLegs());
        try {
            Dog.class.cast(new Animal());
        } catch (ClassCastException e) {
            System.out.println("ClassCastException");
        }
        System.out.println(int.class.getName() + " " + int.class.isPrimitive() + " " + Integer.TYPE.equals(int.class));
    }

    static void methods() throws Exception {
        System.out.println(names(Animal.class.getDeclaredMethods()));
        System.out.println(names(Dog.class.getDeclaredMethods()));
        List<String> publicMethods = new ArrayList<>();
        for (Method m : Dog.class.getMethods())
            if (m.getDeclaringClass() != Object.class) publicMethods.add(m.getDeclaringClass().getSimpleName() + "." + m.getName());
        publicMethods.sort(Comparator.naturalOrder());
        System.out.println(publicMethods);

        Method add = Animal.class.getMethod("add", int.class, int.class);
        System.out.println(add.getName() + " " + add.getReturnType() + " " + add.getParameterCount() + " " + Arrays.toString(add.getParameterTypes()));
        System.out.println(Modifier.toString(add.getModifiers()) + " " + Modifier.isStatic(add.getModifiers()));
        System.out.println(add);
        System.out.println(add.invoke(null, 3, 4));
        System.out.println(Animal.class.getMethod("mul", long.class, double.class).invoke(null, 6L, 1.5));
        // widening of the arguments
        System.out.println(add.invoke(null, (byte) 1, 'a'));
        System.out.println(add.equals(Animal.class.getMethod("add", int.class, int.class)) + " " + (add == Animal.class.getMethod("add", int.class, int.class)));

        Animal cat = new Animal("cat", 4);
        Method greet = Animal.class.getMethod("greet", String.class);
        System.out.println(greet.invoke(cat, "you"));
        // virtual dispatch
        System.out.println(greet.invoke(new Dog(), "you"));
        // interface and default methods
        System.out.println(Greeter.class.getMethod("greet", String.class).invoke(cat, "me"));
        System.out.println(Greeter.class.getMethod("twice", String.class).invoke(new Dog(), "x"));
        System.out.println(Dog.class.getMethod("twice", String.class).getDeclaringClass().getSimpleName());
        System.out.println(Dog.class.getMethod("getLegs").invoke(new Dog()));
        System.out.println(Dog.class.getMethod("fetch", Object.class).invoke(new Dog(), 12));

        Method hidden = Animal.class.getDeclaredMethod("hidden");
        System.out.println(Modifier.isPrivate(hidden.getModifiers()));
        hidden.setAccessible(true);
        System.out.println(hidden.invoke(cat));

        try {
            Animal.class.getMethod("hidden");
        } catch (NoSuchMethodException e) {
            System.out.println("NoSuchMethodException " + e.getMessage());
        }
        try {
            Animal.class.getDeclaredMethod("add", int.class);
        } catch (NoSuchMethodException e) {
            System.out.println("NoSuchMethodException " + e.getMessage());
        }
        try {
            Animal.class.getMethod("fail", String.class).invoke(cat, "boom");
        } catch (InvocationTargetException e) {
            System.out.println("InvocationTargetException caused by " + exception(e.getCause()) + " " + (e.getTargetException() == e.getCause()));
        }
        try {
            greet.invoke(null, "x");
        } catch (NullPointerException e) {
            System.out.println("NPE");
        }
        try {
            greet.invoke("not an animal", "x");
        } catch (IllegalArgumentException e) {
            System.out.println("IllegalArgumentException " + e.getMessage());
        }
        try {
            add.invoke(null, 1);
        } catch (IllegalArgumentException e) {
            System.out.println("IllegalArgumentException " + e.getMessage());
        }
        try {
            add.invoke(null, 1, "2");
        } catch (IllegalArgumentException e) {
            System.out.println("IllegalArgumentException " + e.getMessage());
        }
        try {
            add.invoke(null, 1, null);
        } catch (IllegalArgumentException e) {
            System.out.println("IllegalArgumentException");
        }
        Method values = Object.class.getMethod("toString");
        System.out.println(values.invoke(cat));
        System.out.println(Object.class.getMethod("hashCode").invoke("abc"));
    }

    static void constructors() throws Exception {
        List<String> signatures = new ArrayList<>();
        for (Constructor<?> c : Animal.class.getDeclaredConstructors())
            signatures.add(Arrays.toString(c.getParameterTypes()) + " " + Modifier.toString(c.getModifiers()));
        signatures.sort(Comparator.naturalOrder());
        System.out.println(signatures);
        System.out.println(Animal.class.getConstructors().length);

        Constructor<Animal> c = Animal.class.getConstructor(String.class, int.class);
        System.out.println(c.getName() + " " + c.getParameterCount() + " " + c.getDeclaringClass().getSimpleName());
        Animal a = c.newInstance("cow", 4);
        System.out.println(a + " " + Animal.created);
        System.out.println(Animal.class.getConstructor().newInstance());
        System.out.println(Dog.class.getDeclaredConstructor().newInstance().greet("cow"));
        @SuppressWarnings("deprecation")
        Object d = Dog.class.newInstance();
        System.out.println(d);
        Constructor<Animal> priv = Animal.class.getDeclaredConstructor(String.class);
        priv.setAccessible(true);
        System.out.println(priv.newInstance("snake"));
        try {
            Shape.class.getConstructor().newInstance();
        } catch (InstantiationException e) {
            System.out.println("InstantiationException");
        }
        try {
            Animal.class.getConstructor(String.class);
        } catch (NoSuchMethodException e) {
            System.out.println("NoSuchMethodException " + e.getMessage());
        }
        try {
            c.newInstance(null, 4);
        } catch (InvocationTargetException e) {
            System.out.println("InvocationTargetException " + e.getCause());
        } catch (Exception e) {
            System.out.println(exception(e));
        }
        System.out.println(StringBuilder.class.getConstructor(String.class).newInstance("abc").reverse());
        System.out.println(Integer.class.getMethod("parseInt", String.class).invoke(null, "123"));
    }

    static void fields() throws Exception {
        System.out.println(names(Animal.class.getDeclaredFields()));
        System.out.println(names(Dog.class.getFields()));
        Animal cat = new Animal("cat", 4);
        Field name = Animal.class.getField("name");
        System.out.println(name.getName() + " " + name.getType().getSimpleName() + " " + name.getDeclaringClass().getSimpleName() + " " + Modifier.toString(name.getModifiers()));
        System.out.println(name);
        System.out.println(name.get(cat));
        name.set(cat, "tom");
        System.out.println(cat.name);

        Field legs = Animal.class.getDeclaredField("legs");
        System.out.println(legs.getInt(cat) + " " + legs.get(cat) + " " + legs.getLong(cat) + " " + legs.getDouble(cat));
        legs.setInt(cat, 3);
        legs.set(cat, (short) 5);
        System.out.println(cat.getLegs());

        Field secret = Animal.class.getDeclaredField("secret");
        secret.setAccessible(true);
        System.out.println(secret.getLong(cat));
        secret.set(cat, 7);
        System.out.println(secret.get(cat));

        Field created = Animal.class.getField("created");
        int before = created.getInt(null);
        created.set(null, before + 100);
        System.out.println(Animal.created - before);
        System.out.println(Animal.class.getField("KIND").get(null));
        System.out.println(Reflection.class.getDeclaredClasses().length > 0);
        System.out.println(Dog.class.getField("good").getBoolean(new Dog()));

        try {
            Animal.class.getField("secret");
        } catch (NoSuchFieldException e) {
            System.out.println("NoSuchFieldException " + e.getMessage());
        }
        try {
            legs.getInt(null);
        } catch (NullPointerException e) {
            System.out.println("NPE");
        }
        try {
            legs.getInt("not an animal");
        } catch (IllegalArgumentException e) {
            System.out.println("IllegalArgumentException");
        }
        try {
            legs.getBoolean(cat);
        } catch (IllegalArgumentException e) {
            System.out.println("IllegalArgumentException");
        }
        try {
            legs.set(cat, "x");
        } catch (IllegalArgumentException e) {
            System.out.println("IllegalArgumentException");
        }
        try {
            Animal.class.getField("KIND").set(null, "plant");
        } catch (IllegalAccessException e) {
            System.out.println("IllegalAccessException");
        }
    }

    static void arrays() throws Exception {
        int[] ints = (int[]) Array.newInstance(int.class, 3);
        Array.setInt(ints, 0, 5);
        Array.set(ints, 1, 6);
        Array.setShort(ints, 2, (short) 7);
        System.out.println(Arrays.toString(ints) + " " + Array.getLength(ints) + " " + Array.get(ints, 1) + " " + Array.getLong(ints, 2));
        String[][] matrix = (String[][]) Array.newInstance(String.class, 2, 3);
        Array.set(matrix[1], 2, "x");
        System.out.println(Arrays.deepToString(matrix));
        Object strings = Array.newInstance(String.class, 2);
        Array.set(strings, 0, "a");
        System.out.println(Array.get(strings, 0) + " " + strings.getClass().getSimpleName());
        try {
            Array.get(ints, 3);
        } catch (ArrayIndexOutOfBoundsException e) {
            System.out.println("ArrayIndexOutOfBoundsException");
        }
        try {
            Array.set(strings, 1, 1);
        } catch (IllegalArgumentException e) {
            System.out.println("IllegalArgumentException");
        }
        try {
            Array.getInt("no array", 0);
        } catch (IllegalArgumentException e) {
            System.out.println("IllegalArgumentException");
        }
        double[] ds = new double[1];
        Array.setInt(ds, 0, 3);
        System.out.println(Array.getDouble(ds, 0));
    }

    public static void main(String[] args) throws Exception {
        classes();
        methods();
        constructors();
        fields();
        arrays();
    }
}
