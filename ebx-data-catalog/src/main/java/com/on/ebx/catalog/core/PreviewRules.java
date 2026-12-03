package com.on.ebx.catalog.core;

import java.util.List;

/**
 * What the data preview of an asset may show, column by column. Pure: no EBX type, so the rule is tested without an instance.
 * <p>
 * The rule fails closed: a value is shown only when everything known about its column says it may be. A column is shown when its
 * sensitivity is Public or Internal, none of its tags is protected (a tag is protected when its own sensitivity is not Public or
 * Internal, when its family is personal data, or when the reader cannot read it) and no protected tag is waiting for a review on it.
 * Anything else is masked, and the reason says which of those it was, so that the screen can tell the reader what to do about it.
 * <p>
 * A table read at a source through its connection (not a table of this repository, which is read with the reader's own
 * permissions) is masked as a whole when the table itself is protected: there the reader has no right of their own on the data.
 */
public final class PreviewRules
{
	private PreviewRules()
	{
	}

	/** The rows one preview reads, at most. There is no offset: a preview is always the first rows, never a way to page through a table. */
	public static final int ROWS = 20;
	/** The columns one preview describes, at most. */
	public static final int COLUMNS = 200;
	/** The characters of one value, at most. */
	public static final int VALUE_CHARS = 256;
	/** The values of a list shown before "…". */
	public static final int LIST_VALUES = 5;

	/** Why a column is shown or masked; the screen has one sentence per reason ({@code preview.js.reason.<name>}). */
	public enum Reason
	{
		/** Classified Public or Internal, no protected tag: its values are shown. */
		SHOWN,
		/** Nobody classified the column yet. */
		UNCLASSIFIED,
		/** Classified Confidential. */
		CONFIDENTIAL,
		/** Classified Restricted. */
		RESTRICTED,
		/** Carries a tag of the personal data family. */
		PERSONAL_DATA,
		/** Carries a tag whose sensitivity is Confidential or Restricted. */
		SENSITIVE_TAG,
		/** Carries a tag the reader cannot read, or one that no longer exists: nothing says it is harmless. */
		UNKNOWN_TAG,
		/** A protected tag is proposed on the column and nobody decided yet. */
		PENDING_REVIEW,
		/** The table as a whole is protected (a table read at its source). */
		TABLE_PROTECTED,
		/** Not one simple value: a file, a picture, a group of fields. */
		NOT_A_VALUE
	}

	/** What the rule needs to know of one tag. */
	public static final class TagFacts
	{
		final boolean readable;
		final String sensitivity;
		final String family;

		/** A tag the reader reads. */
		public TagFacts(final String pSensitivity, final String pFamily)
		{
			this.readable = true;
			this.sensitivity = pSensitivity;
			this.family = pFamily;
		}

		private TagFacts()
		{
			this.readable = false;
			this.sensitivity = null;
			this.family = null;
		}

		/** A tag that does not exist any more, or that the reader may not read. */
		public static TagFacts unknown()
		{
			return new TagFacts();
		}
	}

	/** Whether a sensitivity lets values be shown: Public or Internal, nothing else (empty included). */
	public static boolean open(final String pSensitivity)
	{
		return "PUBLIC".equals(pSensitivity) || "INTERNAL".equals(pSensitivity);
	}

	/** Why a tag protects what carries it; null when it does not. */
	static Reason tag(final TagFacts pTag)
	{
		if (pTag == null || !pTag.readable)
		{
			return Reason.UNKNOWN_TAG;
		}
		if ("PERSONAL_DATA".equals(pTag.family))
		{
			return Reason.PERSONAL_DATA;
		}
		if (!PreviewRules.open(pTag.sensitivity) || pTag.family == null || pTag.family.trim().isEmpty())
		{
			return Reason.SENSITIVE_TAG;
		}
		return null;
	}

	/**
	 * The decision for one column: its own sensitivity, its tags, and whether a protected tag is proposed on it and waits for a
	 * review. {@code pTags} null (the reader may not read the column's tags) masks: nothing says the column is harmless.
	 */
	public static Reason column(final String pSensitivity, final List<TagFacts> pTags, final boolean pProtectedTagPending)
	{
		if ("RESTRICTED".equals(pSensitivity))
		{
			return Reason.RESTRICTED;
		}
		if ("CONFIDENTIAL".equals(pSensitivity))
		{
			return Reason.CONFIDENTIAL;
		}
		if (pTags == null)
		{
			return Reason.UNKNOWN_TAG;
		}
		Reason worst = null;
		for (final TagFacts tag : pTags)
		{
			final Reason reason = PreviewRules.tag(tag);
			if (reason != null && (worst == null || reason.ordinal() < worst.ordinal()))
			{
				// PERSONAL_DATA, then SENSITIVE_TAG, then UNKNOWN_TAG: the most telling reason first
				worst = reason;
			}
		}
		if (worst != null)
		{
			return worst;
		}
		if (pProtectedTagPending)
		{
			return Reason.PENDING_REVIEW;
		}
		return PreviewRules.open(pSensitivity) ? Reason.SHOWN : Reason.UNCLASSIFIED;
	}

	/**
	 * Whether a table read at its source is protected as a whole: its sensitivity is not Public or Internal, or one of its own
	 * tags is protected. Its columns then all read {@link Reason#TABLE_PROTECTED}.
	 */
	public static boolean tableProtected(final String pSensitivity, final List<TagFacts> pTags)
	{
		if (!PreviewRules.open(pSensitivity) || pTags == null)
		{
			return true;
		}
		for (final TagFacts tag : pTags)
		{
			if (PreviewRules.tag(tag) != null)
			{
				return true;
			}
		}
		return false;
	}

	/** One value as the preview sends it: at most {@link #VALUE_CHARS} characters, no control character. */
	public static String cut(final String pText)
	{
		if (pText == null)
		{
			return null;
		}
		final StringBuilder out = new StringBuilder(Math.min(pText.length(), PreviewRules.VALUE_CHARS));
		for (int i = 0; i < pText.length() && out.length() < PreviewRules.VALUE_CHARS; i++)
		{
			final char c = pText.charAt(i);
			out.append(c == '\n' || c == '\r' || c == '\t' ? ' ' : c < 0x20 || c == 0x7f ? '�' : c);
		}
		if (pText.length() > PreviewRules.VALUE_CHARS)
		{
			out.setLength(PreviewRules.VALUE_CHARS - 1);
			out.append('…');
		}
		return out.toString();
	}
}
