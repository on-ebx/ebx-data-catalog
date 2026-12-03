package com.on.ebx.catalog.ebx;

/** 2026-12-03: planned structures, lot 1 — four eyes on a planned change, locked rows, the id of a deleted change. */
public final class StructureChangesTest
{
	public static void main(final String[] pArgs) throws Exception
	{
		ok(StructureChanges.refusal("ann", "bob", true) == null, "another steward decides");
		ok("structure.refusal.own".equals(StructureChanges.refusal("BOB", " bob ", true)), "the author does not approve their own change");
		ok("structure.refusal.notSteward".equals(StructureChanges.refusal("ann", "bob", false)), "a non-steward does not decide");
		ok("structure.refusal.anonymous".equals(StructureChanges.refusal(null, "bob", true)) && "structure.refusal.anonymous".equals(StructureChanges.refusal(" ", "bob", true)),
			"an anonymous decision is refused");
		ok(StructureChanges.refusal("ann", null, true) == null, "a change without a recorded author can be decided by a steward");

		final java.lang.reflect.Method editable = Class.forName("com.on.ebx.catalog.ebx.trigger.StructureChangeItemTrigger").getDeclaredMethod("editable", String.class);
		editable.setAccessible(true);
		ok(Boolean.TRUE.equals(editable.invoke(null, "DRAFT")) && Boolean.TRUE.equals(editable.invoke(null, "REJECTED")) && Boolean.TRUE.equals(editable.invoke(null, (Object) null)),
			"rows of a draft or rejected change can be changed");
		ok(Boolean.FALSE.equals(editable.invoke(null, "APPROVED")) && Boolean.FALSE.equals(editable.invoke(null, "DELIVERED")), "rows of an approved or delivered change are locked");

		final java.lang.reflect.Method idOf = Class.forName("com.on.ebx.catalog.ebx.trigger.StructureChangeTrigger").getDeclaredMethod("idOf", String.class);
		idOf.setAccessible(true);
		ok("7".equals(idOf.invoke(null, "/root/StructureChange[./id=7]")), "id of a deleted change");
		ok("12".equals(idOf.invoke(null, "/root/StructureChange[./id='12']")), "quoted id");
		ok(idOf.invoke(null, "/root/StructureChange") == null && idOf.invoke(null, (Object) null) == null, "no id, no cascade");
		System.out.println("PASS: planned structure changes (four eyes, locked rows of an approved change, id of a deleted change)");
	}

	private static void ok(final boolean pCondition, final String pWhy)
	{
		if (!pCondition)
		{
			throw new AssertionError(pWhy);
		}
	}
}
