package com.on.ebx.catalog.ebx;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Audit D3-08: the invariant that lets {@link FieldAccess} answer a field of the catalog's own tables from the record's answer, held by a test and not
 * only by a comment. On those tables the answer for (record, field) is "the dataset-level answer, then: is the record readable". That is exact as long as
 * (1) the only field rule the module registers is {@code CatalogTableRights.AdministeredFieldRule}, which depends on the session alone, and (2) no
 * record rule looks at the field it is asked about (its {@code SchemaNode} parameter). A future rule that breaks either would be ignored on the cards of the
 * explorers while EBX applied it in its own screens. Read from the sources (argument: the module's java root, {@code .../src/main/java}); plus the table
 * numbering that replaced {@code System.identityHashCode} in the key of an answer.
 */
public final class FieldAccessTest
{
	private static final Pattern RULE = Pattern.compile("getPermission\\(\\s*(?:final\\s+)?Adaptation\\s+\\w+,\\s*(?:final\\s+)?Session\\s+\\w+,\\s*(?:final\\s+)?SchemaNode\\s+(\\w+)\\s*\\)\\s*\\{");

	private FieldAccessTest()
	{
	}

	public static void main(final String[] pArgs) throws Exception
	{
		numbering();
		if (pArgs.length > 0) sources(new File(pArgs[0]));
		System.out.println("PASS: FieldAccess (table numbering" + (pArgs.length > 0 ? ", rule invariants read from the sources" : "") + ")");
	}

	static void numbering()
	{
		final FieldAccess.Ordinals ordinals = new FieldAccess.Ordinals();
		final Object a = new String("table");
		final Object b = new String("table"); // equal, not the same object: two table objects of the same path
		check(a.equals(b) && a != b, "the fixture is two equal objects");
		check(ordinals.of(a) == 1 && ordinals.of(b) == 2, "two table objects of one path get two numbers");
		check(ordinals.of(a) == 1 && ordinals.of(b) == 2, "a number is stable for an object");
		check(ordinals.of(new Object()) == 3, "numbers follow the order met, never repeat");
	}

	static void sources(final File pRoot) throws Exception
	{
		final List<File> files = new ArrayList<File>();
		collect(pRoot, files);
		check(!files.isEmpty(), "no java source under " + pRoot);
		int rules = 0, fieldRegistrations = 0;
		for (final File file : files)
		{
			final String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
			final Matcher m = RULE.matcher(text);
			while (m.find())
			{
				rules++;
				final String node = m.group(1);
				final String body = body(text, m.end() - 1);
				// handing the node on to another rule is allowed (RecordRule, ProcessWorkflowAccessRule); reading it is not
				final String own = body.replaceAll("\\.getPermission\\([^()]*\\)", "");
				check(!Pattern.compile("\\b" + node + "\\b").matcher(own).find(),
					file.getName() + ": a rule reads its SchemaNode parameter '" + node + "': FieldAccess answers a field of the catalog's own tables from the record's answer, so a rule that depends on the field breaks it (D3-08)");
			}
			final Matcher registration = Pattern.compile("setAccessRuleOnNode\\(([^;]*)\\);").matcher(text);
			while (registration.find())
			{
				fieldRegistrations++;
				check(file.getName().equals("CatalogTableRights.java") && registration.group(1).trim().endsWith(", pAdministered"),
					file.getName() + ": a field rule other than AdministeredFieldRule is registered (" + registration.group(0) + "): FieldAccess.ownTable would no longer be exact (D3-08)");
			}
		}
		check(rules >= 7, "the scan found " + rules + " access rules, 7 expected (a vacuous pass is a failure)");
		check(fieldRegistrations >= 1, "the one field-rule registration (AdministeredFieldRule) was not found");
		final String access = new String(Files.readAllBytes(new File(pRoot, "com/on/ebx/catalog/ebx/FieldAccess.java").toPath()), StandardCharsets.UTF_8);
		check(!access.contains("System.identityHashCode("), "FieldAccess keys an answer by System.identityHashCode, which is not unique (D3-08): use Ordinals");
		final String registration = new String(Files.readAllBytes(new File(pRoot, "com/on/ebx/catalog/ebx/CatalogTableRights.java").toPath()), StandardCharsets.UTF_8);
		check(registration.contains("new AdministeredFieldRule()"), "CatalogTableRights no longer builds the AdministeredFieldRule the invariant names");
	}

	/** The text between the brace at {@code pOpen} and its match. */
	private static String body(final String pText, final int pOpen)
	{
		int depth = 0;
		for (int i = pOpen; i < pText.length(); i++)
		{
			final char c = pText.charAt(i);
			if (c == '{') depth++;
			else if (c == '}' && --depth == 0) return pText.substring(pOpen, i + 1);
		}
		throw new AssertionError("unbalanced braces");
	}

	private static void collect(final File pDirectory, final List<File> pOut)
	{
		final File[] children = pDirectory.listFiles();
		if (children == null) return;
		for (final File child : children)
		{
			if (child.isDirectory()) collect(child, pOut);
			else if (child.getName().endsWith(".java")) pOut.add(child);
		}
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition) throw new AssertionError(pMessage);
	}
}
