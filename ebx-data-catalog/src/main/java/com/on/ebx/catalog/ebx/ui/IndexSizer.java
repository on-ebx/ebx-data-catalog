package com.on.ebx.catalog.ebx.ui;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * D2-04: an estimate of the heap an index holds, to cap the cache in bytes and not only in entries. Walks the object graph:
 * strings, boxed values, arrays, collections and maps by their public API, the module's own classes (package
 * {@code com.on.ebx.catalog}) field by field; any other class counts a flat 32 bytes (never reflected on: the JDK's own
 * classes are closed to reflection on recent JVMs). A collection or array of more than {@link #SAMPLE} elements is measured on its
 * first {@link #SAMPLE} and scaled (the largest collection or map met gives the row count of the log line), so the walk costs milliseconds on 100,000 rows. An estimate, within a factor two of the real
 * heap on the shapes of the indexes; a shared string counts once per reference seen (it errs high).
 */
final class IndexSizer
{
	static final int SAMPLE = 512;
	private static final long OBJECT = 16;
	private static final long REFERENCE = 8;

	static final class Size
	{
		long bytes;
		long rows;
	}

	private IndexSizer()
	{
	}

	static Size estimate(final Object pValue)
	{
		final Size size = new Size();
		try
		{
			size.bytes = IndexSizer.of(pValue, new IdentityHashMap<Object, Boolean>(), size, 0);
		}
		catch (final RuntimeException | StackOverflowError unmeasurable)
		{
			size.bytes = 0; // never costs the build; the entry then counts only toward the entry limit
		}
		return size;
	}

	private static long of(final Object pValue, final Map<Object, Boolean> pSeen, final Size pSize, final int pDepth)
	{
		if (pValue == null) return 0;
		if (pDepth > 40) return 0;
		if (pValue instanceof String) return OBJECT + 24 + 2L * ((String) pValue).length();
		if (pValue instanceof Number || pValue instanceof Boolean || pValue instanceof Character) return OBJECT;
		if (pValue instanceof Enum) return 0;
		if (pSeen.put(pValue, Boolean.TRUE) != null) return 0;
		final Class<?> type = pValue.getClass();
		if (type.isArray())
		{
			final int length = java.lang.reflect.Array.getLength(pValue);
			final Class<?> component = type.getComponentType();
			if (component.isPrimitive()) return OBJECT + (long) length * IndexSizer.primitive(component);
			return OBJECT + (long) length * REFERENCE + IndexSizer.sampled(new ArrayIterator(pValue, length), length, pSeen, pSize, pDepth);
		}
		if (pValue instanceof Collection)
		{
			final Collection<?> c = (Collection<?>) pValue;
			pSize.rows = Math.max(pSize.rows, c.size());
			return 48 + (long) c.size() * 40 + IndexSizer.sampled(c.iterator(), c.size(), pSeen, pSize, pDepth);
		}
		if (pValue instanceof Map)
		{
			final Map<?, ?> m = (Map<?, ?>) pValue;
			pSize.rows = Math.max(pSize.rows, m.size());
			final List<Object> both = new ArrayList<Object>();
			int n = 0;
			for (final Map.Entry<?, ?> e : m.entrySet())
			{
				if (n++ >= SAMPLE) break;
				both.add(e.getKey());
				both.add(e.getValue());
			}
			final long sample = IndexSizer.sampled(both.iterator(), both.size(), pSeen, pSize, pDepth);
			return 48 + (long) m.size() * 48 + (n == 0 ? 0 : sample * m.size() / n);
		}
		if (!type.getName().startsWith("com.on.ebx.catalog")) return 32;
		long total = OBJECT;
		for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass())
			for (final Field f : c.getDeclaredFields())
			{
				if (Modifier.isStatic(f.getModifiers())) continue;
				if (f.getType().isPrimitive())
				{
					total += IndexSizer.primitive(f.getType());
					continue;
				}
				total += REFERENCE;
				try
				{
					f.setAccessible(true);
					total += IndexSizer.of(f.get(pValue), pSeen, pSize, pDepth + 1);
				}
				catch (final Exception | LinkageError closed)
				{
					total += 32;
				}
			}
		return total;
	}

	/** The size of the first {@link #SAMPLE} elements, scaled to {@code pCount}. */
	private static long sampled(final Iterator<?> pElements, final int pCount, final Map<Object, Boolean> pSeen, final Size pSize, final int pDepth)
	{
		long sum = 0;
		int n = 0;
		while (pElements.hasNext() && n < SAMPLE)
		{
			sum += IndexSizer.of(pElements.next(), pSeen, pSize, pDepth + 1);
			n++;
		}
		return n == 0 ? 0 : n >= pCount ? sum : sum * pCount / n;
	}

	private static int primitive(final Class<?> pType)
	{
		if (pType == long.class || pType == double.class) return 8;
		if (pType == int.class || pType == float.class) return 4;
		if (pType == short.class || pType == char.class) return 2;
		return 1;
	}

	private static final class ArrayIterator implements Iterator<Object>
	{
		private final Object array;
		private final int length;
		private int next;

		ArrayIterator(final Object pArray, final int pLength)
		{
			this.array = pArray;
			this.length = pLength;
		}

		@Override
		public boolean hasNext()
		{
			return this.next < this.length;
		}

		@Override
		public Object next()
		{
			return java.lang.reflect.Array.get(this.array, this.next++);
		}

		@Override
		public void remove()
		{
			throw new UnsupportedOperationException();
		}
	}
}
