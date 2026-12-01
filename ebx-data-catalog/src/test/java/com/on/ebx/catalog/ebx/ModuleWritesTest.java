package com.on.ebx.catalog.ebx;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 2026-12-01: a "before" trigger recognises the module's own write with {@link ModuleWrites#active()}. The first version of the push
 * trigger asked the trigger context's {@code isAllPrivileges()}, which says something else (whether the TRIGGER asked to write
 * regardless of permissions) and is always false there: on an instance nobody could approve or reject a push. The second part reads
 * the trigger sources so that the mistake does not come back.
 */
public final class ModuleWritesTest
{
	public static void main(final String[] pArgs) throws Exception
	{
		ok(!ModuleWrites.active(), "idle: not a module write");
		final boolean[] seen = new boolean[3];
		ModuleWrites.privileged(null, () -> {
			seen[0] = ModuleWrites.active();
			ModuleWrites.privileged(null, () -> seen[1] = ModuleWrites.active());
			seen[2] = ModuleWrites.active();
		});
		ok(seen[0] && seen[1] && seen[2], "inside a module write, nested ones included");
		ok(!ModuleWrites.active(), "over: not a module write any more");
		try
		{
			ModuleWrites.privileged(null, () -> {
				throw new IllegalStateException("x");
			});
			throw new AssertionError("the failure of the body must come out");
		}
		catch (final IllegalStateException expected)
		{
			ok(!ModuleWrites.active(), "a body that fails leaves no mark");
		}
		final boolean[] other = new boolean[1];
		ModuleWrites.privileged(null, () -> {
			final Thread t = new Thread(() -> other[0] = ModuleWrites.active());
			t.start();
			try
			{
				t.join();
			}
			catch (final InterruptedException ex)
			{
				Thread.currentThread().interrupt();
			}
		});
		ok(!other[0], "another thread is not inside the write");
		final File triggers = new File(pArgs.length > 0 ? pArgs[0] : "ebx-data-catalog/src/main/java", "com/on/ebx/catalog/ebx/trigger");
		final File[] files = triggers.listFiles();
		ok(files != null && files.length > 10, "trigger sources found in " + triggers);
		for (final File f : files)
		{
			if (f.getName().endsWith(".java"))
			{
				ok(!text(f).replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("//[^\n]*", "").contains(".isAllPrivileges()"),
					f.getName() + " asks a trigger context isAllPrivileges(): it is not the mode of the procedure, use ModuleWrites.active()");
			}
		}
		System.out.println("PASS: ModuleWritesTest (mark set inside a module write only, nested, cleared on failure, per thread; no trigger asks isAllPrivileges())");
	}

	private static String text(final File pFile) throws IOException
	{
		return new String(Files.readAllBytes(pFile.toPath()), StandardCharsets.UTF_8);
	}

	private static void ok(final boolean pCondition, final String pWhat)
	{
		if (!pCondition)
		{
			throw new AssertionError(pWhat);
		}
	}
}
