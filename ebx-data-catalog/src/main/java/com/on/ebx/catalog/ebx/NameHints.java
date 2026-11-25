package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Tag suggestions from a column name, on whole words only. A column name such as
 * {@code ErpAttributes/DistributionChannel} or {@code OPERATING_COMPANY} is split into words
 * ({@code erp attributes / distribution channel}); a hint matches a sequence of words of the last
 * segment, never a piece of a word ("rib" in "attributes", "pan" in "company", "pay" in "payer").
 * <p>
 * The vocabulary is data, not code: each {@code Tag} row carries its {@code nameHints}, the
 * {@code dataTypes} it accepts and its {@code peopleOnly} flag, and {@link Tagging} hands the active
 * rows over as {@link Rule}s. Hint syntax (case and accents ignored):
 * <ul>
 * <li>{@code email}, {@code bank account}: words that must follow each other in the name;
 * {@code diagnos*}: any word starting with the stem;</li>
 * <li>{@code =pan}: the phrase must be the whole name (for the short or ambiguous ones);</li>
 * <li>{@code -web}: no match when the name has this word ({@code WebAddress} is not a postal
 * address);</li>
 * <li>{@code @line1}: a part that says nothing on its own; it counts when the group path matches a
 * phrase of the tag ({@code Address/Line1}, {@code addresses[].number}).</li>
 * </ul>
 * What stays here is language, shared by every tag: a name ending with a qualifier
 * ({@code PhoneType}, {@code EmailOptIn}, {@code IbanStatus}) is about the data, not the data itself,
 * unless the hint itself ends with that word ({@code card expiry}); and the words that tell the rows
 * describe people. No EBX dependency.
 */
final class NameHints
{
	private NameHints()
	{
	}

	/** A hint that matched: the tag code and the words that matched, for the evidence. */
	static final class Hit
	{
		final String tag;
		final String words;
		final boolean fromGroup;

		Hit(final String pTag, final String pWords, final boolean pFromGroup)
		{
			this.tag = pTag;
			this.words = pWords;
			this.fromGroup = pFromGroup;
		}

		@Override
		public String toString()
		{
			return this.tag + "(" + this.words + (this.fromGroup ? ", group" : "") + ")";
		}
	}

	/** One phrase of a hint: its words (a trailing {@code *} accepts any word starting with the stem), and whether it must be the whole name. */
	static final class Phrase
	{
		final String[] words;
		final boolean whole;

		Phrase(final String[] pWords, final boolean pWhole)
		{
			this.words = pWords;
			this.whole = pWhole;
		}
	}

	/** The name rules of one tag, read from its row. */
	static final class Rule
	{
		final String tag;
		final List<Phrase> phrases = new ArrayList<Phrase>();
		final Set<String> exclusions = new HashSet<String>();
		final Set<String> parts = new HashSet<String>();
		/** Normalised types the tag accepts; empty = any type. */
		final Set<String> dataTypes = new HashSet<String>();
		/** Suggested only when the rows describe people (contact data of a store or a company is not personal). */
		final boolean peopleOnly;
		/**
		 * A column matching this rule tells that its group describes people: a personal-data tag of
		 * confidential sensitivity or above that is not itself limited to people (a name, a birth date,
		 * a passport number).
		 */
		final boolean personEvidence;

		Rule(final String pTag, final String pFamily, final String pSensitivity, final Collection<String> pHints, final Collection<String> pDataTypes,
			final boolean pPeopleOnly)
		{
			this.tag = pTag;
			this.peopleOnly = pPeopleOnly;
			this.personEvidence = "PERSONAL_DATA".equals(pFamily) && !pPeopleOnly && ("CONFIDENTIAL".equals(pSensitivity) || "RESTRICTED".equals(pSensitivity));
			if (pHints != null)
			{
				for (final String hint : pHints)
				{
					this.add(hint);
				}
			}
			if (pDataTypes != null)
			{
				for (final String type : pDataTypes)
				{
					if (type != null && !type.trim().isEmpty()) this.dataTypes.add(type.trim().toUpperCase(Locale.ENGLISH));
				}
			}
		}

		/** Parses one hint of the syntax above; words are normalised like column names, so "prénom" and "firstName" work. */
		void add(final String pHint)
		{
			String hint = pHint == null ? "" : pHint.trim();
			if (hint.isEmpty())
			{
				return;
			}
			final char kind = hint.charAt(0);
			if (kind == '-' || kind == '@' || kind == '=')
			{
				hint = hint.substring(1).trim();
			}
			final List<String> words = new ArrayList<String>();
			for (final String token : hint.split("\\s+"))
			{
				final boolean stem = token.endsWith("*");
				final List<String> split = NameHints.words(stem ? token.substring(0, token.length() - 1) : token);
				if (split.isEmpty()) continue;
				if (stem) split.set(split.size() - 1, split.get(split.size() - 1) + "*");
				words.addAll(split);
			}
			if (words.isEmpty())
			{
				return;
			}
			if (kind == '-')
			{
				this.exclusions.addAll(words);
			}
			else if (kind == '@')
			{
				this.parts.addAll(words);
			}
			else
			{
				this.phrases.add(new Phrase(words.toArray(new String[words.size()]), kind == '='));
			}
		}
	}

	/** A last word that makes the column a property of the data (its type, its status...), not the data. */
	static final Set<String> QUALIFIERS = NameHints.set("type", "types", "kind", "category", "flag", "status", "state", "count", "nb", "format",
		"indicator", "ind", "verified", "validated", "valid", "validity", "consent", "optin", "opt", "optout", "preference", "preferences", "template",
		"policy", "domain", "label", "enabled", "allowed", "required", "mandatory", "length", "masked", "expiry", "expiration", "expires", "updated",
		"changed", "reset", "source", "provider", "country", "currency", "frequency", "grade", "level", "band", "scale", "range", "rule", "rules", "holder",
		"owner", "warning", "warnings");

	/** Words of an asset name or of a column that tell the rows are people. */
	static final Set<String> PERSON_WORDS = NameHints.set("person", "persons", "people", "individual", "individuals", "customer", "customers",
		"client", "clients", "consumer", "consumers", "representative", "representatives", "employee", "employees", "staff", "worker", "workers", "user", "users",
		"member", "members", "patient", "patients", "lead", "leads", "prospect", "prospects", "household", "households", "citizen", "citizens",
		"candidate", "candidates", "applicant", "applicants", "student", "students", "beneficiary", "beneficiaries", "subscriber", "subscribers",
		"salarie", "salaries", "personne", "personnes", "adherent", "adherents", "btoc", "b2c", "gender", "sex", "civility", "civilite", "salutation");

	/**
	 * The tags suggested by a column name.
	 *
	 * @param pName the column name, possibly a path ({@code Group/Sub/Field})
	 * @param pDataType the catalog's normalised type, or null when unknown
	 * @param pPersonTable whether the asset describes people (see {@link #describesPeople})
	 * @param pRules the rules of the active tags
	 */
	static List<Hit> match(final String pName, final String pDataType, final boolean pPersonTable, final Collection<Rule> pRules)
	{
		final List<Hit> out = new ArrayList<Hit>();
		if (pName == null || pName.trim().isEmpty())
		{
			return out;
		}
		final List<String> leaf = NameHints.leaf(pName);
		if (leaf.isEmpty())
		{
			return out;
		}
		final List<String> groups = NameHints.words(NameHints.group(pName));
		for (final Rule rule : pRules)
		{
			if (pDataType != null && !rule.dataTypes.isEmpty() && !rule.dataTypes.contains(pDataType))
			{
				continue;
			}
			if (rule.peopleOnly && !pPersonTable)
			{
				continue;
			}
			if (!Collections.disjoint(leaf, rule.exclusions))
			{
				continue;
			}
			String words = NameHints.inName(leaf, rule);
			boolean fromGroup = false;
			if (words == null && rule.parts.contains(leaf.get(leaf.size() - 1)))
			{
				// Address/Line1, address/number: the group gives the meaning
				final String group = NameHints.find(groups, rule.phrases, false);
				if (group != null)
				{
					words = group + " / " + NameHints.join(leaf, 0, leaf.size());
					fromGroup = true;
				}
			}
			if (words != null)
			{
				out.add(new Hit(rule.tag, words, fromGroup));
			}
		}
		return out;
	}

	/**
	 * True when the rows of a column describe persons: the asset name or the column's group path
	 * speaks of persons ({@code Customer}, {@code people[]}), or a column of the same group does
	 * ({@code FIRST_NAME}, {@code gender}, any tag with {@link Rule#personEvidence}). Only the same
	 * group counts, so the {@code contacts[]} of a company do not make its {@code addresses[]} personal.
	 */
	static boolean describesPeople(final String pAssetName, final String pColumnName, final Collection<String> pColumnNames, final Collection<Rule> pRules)
	{
		final List<String> context = NameHints.words(pAssetName == null ? "" : pAssetName);
		// "contact" alone is ambiguous: a Contact table or a contacts[] list holds people, the
		// Contact/ContactDetails group of a hotel or a company holds its switchboard
		final String last = context.isEmpty() ? "" : context.get(context.size() - 1);
		final String group = pColumnName == null ? "" : NameHints.group(pColumnName);
		final List<String> groupWords = NameHints.words(group);
		if (last.equals("contact") || last.equals("contacts") || groupWords.contains("contacts"))
		{
			return true;
		}
		context.addAll(groupWords);
		for (final String w : context)
		{
			if (NameHints.PERSON_WORDS.contains(w)) return true;
		}
		for (final String column : pColumnNames)
		{
			if (column == null || !NameHints.group(column).equals(group)) continue;
			final List<String> leaf = NameHints.leaf(column);
			if (leaf.isEmpty()) continue;
			if (leaf.size() == 1 && NameHints.PERSON_WORDS.contains(leaf.get(0))) return true;
			for (final Rule rule : pRules)
			{
				if (rule.personEvidence && Collections.disjoint(leaf, rule.exclusions) && NameHints.inName(leaf, rule) != null)
				{
					return true;
				}
			}
		}
		return false;
	}

	/** The words of the last segment of a name: {@code Address/City}, {@code addresses[].city}, {@code location.city} → city. */
	static List<String> leaf(final String pName)
	{
		final String[] segments = pName.split("[/.]");
		return segments.length == 0 ? new ArrayList<String>() : NameHints.words(segments[segments.length - 1]);
	}

	/** Everything before the last segment, normalised ({@code addresses[].city} → "addresses"), "" for a plain name. */
	static String group(final String pName)
	{
		final String[] segments = pName.split("[/.]");
		final StringBuilder sb = new StringBuilder();
		for (int i = 0; i < segments.length - 1; i++)
		{
			for (final String w : NameHints.words(segments[i]))
			{
				if (sb.length() > 0) sb.append(' ');
				sb.append(w);
			}
		}
		return sb.toString();
	}

	/**
	 * A phrase of the rule in the last segment of a name. When the name ends with a qualifier, only a
	 * phrase that ends with that very word counts ({@code CardExpiry} for "card expiry", not
	 * {@code PhoneType} for "phone").
	 */
	static String inName(final List<String> pLeaf, final Rule pRule)
	{
		final boolean qualified = pLeaf.size() > 1 && NameHints.QUALIFIERS.contains(pLeaf.get(pLeaf.size() - 1));
		return NameHints.find(pLeaf, pRule.phrases, qualified);
	}

	/** The first phrase found as consecutive words (ending at the last word when {@code pAtEnd}), or null. */
	static String find(final List<String> pWords, final List<Phrase> pPhrases, final boolean pAtEnd)
	{
		for (final Phrase phrase : pPhrases)
		{
			final int n = phrase.words.length;
			if (phrase.whole && n != pWords.size())
			{
				continue;
			}
			for (int start = pAtEnd ? pWords.size() - n : 0; start >= 0 && start + n <= pWords.size(); start++)
			{
				boolean all = true;
				for (int k = 0; k < n && all; k++)
				{
					final String expected = phrase.words[k];
					final String word = pWords.get(start + k);
					all = expected.endsWith("*") ? word.startsWith(expected.substring(0, expected.length() - 1)) : word.equals(expected);
				}
				if (all)
				{
					return NameHints.join(pWords, start, start + n);
				}
			}
		}
		return null;
	}

	/**
	 * Splits a name into lower-case words: on anything not a letter or a digit, between a lower case
	 * and an upper case letter, and before the last capital of an acronym ({@code IBANCode} →
	 * iban code). Digits stay with the word before them (line1). Accents are dropped (prénom → prenom).
	 */
	static List<String> words(final String pName)
	{
		final String plain = java.text.Normalizer.normalize(pName, java.text.Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
		final String spaced = plain.replaceAll("([a-z0-9])([A-Z])", "$1 $2").replaceAll("([A-Z]+)([A-Z][a-z])", "$1 $2");
		final List<String> out = new ArrayList<String>();
		for (final String w : spaced.toLowerCase(Locale.ENGLISH).split("[^a-z0-9]+"))
		{
			if (!w.isEmpty()) out.add(w);
		}
		return out;
	}

	static String join(final List<String> pWords, final int pFrom, final int pTo)
	{
		final StringBuilder sb = new StringBuilder();
		for (int i = pFrom; i < pTo; i++)
		{
			if (sb.length() > 0) sb.append(' ');
			sb.append(pWords.get(i));
		}
		return sb.toString();
	}

	static Set<String> set(final String... pValues)
	{
		return new HashSet<String>(Arrays.asList(pValues));
	}
}
