package com.on.ebx.catalog.ebx;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Data quality (2026-11-25): the pure part of the quality engine, with no EBX type so it is tested on its own.
 *
 * <p>A {@link Check} is fed every value of a column (and, for a comparison, the value of the secondary column on the same
 * record); it counts the evaluated and failed records and keeps the keys of the first failures. {@link #status} places a
 * score against the target and acceptable thresholds, {@link #rollup} averages scores weighted by criticality, the way an
 * asset, a glossary term or a data product gets its score from its rules.</p>
 */
public final class DQEvaluation
{
	/** At most this many failing record keys are kept with a run. */
	public static final int MAX_FAILED_KEYS = 50;

	private DQEvaluation()
	{
	}

	/** The rule of an occurrence, as the engine needs it. */
	public static final class Rule
	{
		public final String type;
		public final String expression;
		public final String minValue;
		public final String maxValue;

		public Rule(final String pType, final String pExpression, final String pMinValue, final String pMaxValue)
		{
			this.type = pType == null ? "NOT_NULL" : pType.toUpperCase(Locale.ENGLISH);
			this.expression = DQEvaluation.trim(pExpression);
			this.minValue = DQEvaluation.trim(pMinValue);
			this.maxValue = DQEvaluation.trim(pMaxValue);
		}
	}

	/** Counts the records of one rule run. */
	public static final class Check
	{
		private final Rule rule;
		private final Date now;
		private final Pattern pattern;
		private final Set<String> allowed;
		private final Set<String> reference;
		private final Map<String, Integer> seen = new HashMap<String, Integer>();
		private final Map<String, String> firstKeyOfValue = new HashMap<String, String>();
		private final Set<String> duplicateValues = new HashSet<String>();
		private final List<String> failedKeys = new ArrayList<String>();
		private final Set<String> failedKeySet = new HashSet<String>();
		private int keyLimit = DQEvaluation.MAX_FAILED_KEYS;
		private long evaluated;
		private long failed;
		private String configurationError;

		/**
		 * @param pReference the values of the reference column, for {@link Rule#type} REFERENCE_CHECK (null otherwise)
		 * @param pNow the instant FRESHNESS measures ages from
		 */
		public Check(final Rule pRule, final Collection<String> pReference, final Date pNow)
		{
			this.rule = pRule;
			this.now = pNow == null ? new Date() : pNow;
			Pattern p = null;
			if ("FORMAT_REGEX".equals(pRule.type))
			{
				if (pRule.expression == null)
				{
					this.configurationError = "dq.config.formatNeedsRegex";
				}
				else
				{
					try
					{
						p = BoundedRegex.compileChecked(pRule.expression);
					}
					catch (final IllegalArgumentException bad)
					{
						this.configurationError = bad.getMessage();
					}
				}
			}
			this.pattern = p;
			if ("ENUM_WHITELIST".equals(pRule.type))
			{
				this.allowed = new HashSet<String>();
				if (pRule.expression != null)
				{
					for (final String v : pRule.expression.split("\\|"))
					{
						if (!v.trim().isEmpty())
						{
							this.allowed.add(v.trim());
						}
					}
				}
				if (this.allowed.isEmpty())
				{
					this.configurationError = "dq.config.valuesNeeded";
				}
			}
			else
			{
				this.allowed = null;
			}
			this.reference = pReference == null ? null : new HashSet<String>(pReference);
			if ("REFERENCE_CHECK".equals(pRule.type) && this.reference == null)
			{
				this.configurationError = "dq.config.referenceNeeded";
			}
			if (("RANGE_CHECK".equals(pRule.type)) && pRule.minValue == null && pRule.maxValue == null)
			{
				this.configurationError = "dq.config.rangeNeedsBound";
			}
			// 2026-12-01: a bound or a length that is not a number made the rule pass on every record
			else if ("RANGE_CHECK".equals(pRule.type)
				&& (pRule.minValue != null && DQEvaluation.number(pRule.minValue) == null || pRule.maxValue != null && DQEvaluation.number(pRule.maxValue) == null))
			{
				this.configurationError = "dq.config.rangeNotNumber";
			}
			if ("STRING_MAX_LENGTH".equals(pRule.type) && DQEvaluation.number(pRule.maxValue != null ? pRule.maxValue : pRule.expression) == null
				|| "STRING_MIN_LENGTH".equals(pRule.type) && DQEvaluation.number(pRule.minValue != null ? pRule.minValue : pRule.expression) == null)
			{
				this.configurationError = "dq.config.lengthNotNumber";
			}
			if ("FRESHNESS".equals(pRule.type) && DQEvaluation.number(pRule.minValue) == null)
			{
				this.configurationError = "dq.config.freshnessNeedsAge";
			}
		}

		/**
		 * The reason the rule cannot run as configured, or null: a bundle key {@code dq.config.*} (this class stays without the
		 * bundles; the engine reads the text), or for a refused regular expression the message of its check.
		 */
		public String configurationError()
		{
			return this.configurationError;
		}

		/**
		 * Feeds one record.
		 *
		 * @param pKey the record's primary key (kept for the first failures)
		 * @param pValue the value of the column, as text (null when empty)
		 * @param pSecondary the value of the secondary column on the same record (comparison), or null
		 */
		public void accept(final String pKey, final Object pValue, final Object pSecondary)
		{
			this.evaluated++;
			final String text = DQEvaluation.text(pValue);
			if (!this.passes(pKey, pValue, text, pSecondary))
			{
				this.fail(pKey);
			}
		}

		private boolean passes(final String pKey, final Object pValue, final String pText, final Object pSecondary)
		{
			final String t = this.rule.type;
			if ("NOT_NULL".equals(t))
			{
				return pText != null;
			}
			if (pText == null)
			{
				// every other rule judges values only; completeness is the job of NOT_NULL
				return true;
			}
			if ("UNIQUE".equals(t))
			{
				final Integer n = this.seen.get(pText);
				if (n == null)
				{
					this.seen.put(pText, Integer.valueOf(1));
					this.firstKeyOfValue.put(pText, pKey);
					return true;
				}
				this.seen.put(pText, Integer.valueOf(n.intValue() + 1));
				if (this.duplicateValues.add(pText))
				{
					// the first record with this value fails as well: both are duplicates
					this.fail(this.firstKeyOfValue.get(pText));
				}
				return false;
			}
			if ("RANGE_CHECK".equals(t))
			{
				final BigDecimal v = DQEvaluation.number(pText);
				if (v == null)
				{
					return false;
				}
				final BigDecimal min = DQEvaluation.number(this.rule.minValue), max = DQEvaluation.number(this.rule.maxValue);
				return (min == null || v.compareTo(min) >= 0) && (max == null || v.compareTo(max) <= 0);
			}
			if ("FORMAT_REGEX".equals(t))
			{
				return this.pattern != null && BoundedRegex.matchesOne(this.pattern, pText);
			}
			if ("ENUM_WHITELIST".equals(t))
			{
				return this.allowed != null && this.allowed.contains(pText);
			}
			if ("STRING_MAX_LENGTH".equals(t))
			{
				final BigDecimal max = DQEvaluation.number(this.rule.maxValue != null ? this.rule.maxValue : this.rule.expression);
				return max == null || pText.length() <= max.intValue();
			}
			if ("STRING_MIN_LENGTH".equals(t))
			{
				final BigDecimal min = DQEvaluation.number(this.rule.minValue != null ? this.rule.minValue : this.rule.expression);
				return min == null || pText.length() >= min.intValue();
			}
			if ("REFERENCE_CHECK".equals(t))
			{
				return this.reference != null && this.reference.contains(pText);
			}
			if ("CROSS_FIELD".equals(t))
			{
				return DQEvaluation.compare(pValue, pSecondary, this.rule.expression == null ? "=" : this.rule.expression);
			}
			if ("FRESHNESS".equals(t))
			{
				if (!(pValue instanceof Date))
				{
					return false;
				}
				final BigDecimal days = DQEvaluation.number(this.rule.minValue);
				return days == null || this.now.getTime() - ((Date) pValue).getTime() <= days.multiply(BigDecimal.valueOf(86400000L)).longValue();
			}
			return true;
		}

		private void fail(final String pKey)
		{
			this.failed++;
			if (pKey != null && this.failedKeys.size() < this.keyLimit && this.failedKeySet.add(pKey))
			{
				this.failedKeys.add(pKey);
			}
		}

		/** Keeps up to {@code pMax} failing keys instead of 50: the failed-rows export wants them all. */
		public Check keepKeys(final int pMax)
		{
			this.keyLimit = pMax;
			return this;
		}

		public long evaluated()
		{
			return this.evaluated;
		}

		public long failed()
		{
			return Math.min(this.failed, this.evaluated);
		}

		public List<String> failedKeys()
		{
			return this.failedKeys;
		}

		/** Share of the evaluated records that pass, 0-100 with two decimals; 100 when nothing was evaluated. */
		public BigDecimal score()
		{
			return DQEvaluation.score(this.evaluated, this.failed());
		}
	}

	/**
	 * Share of passing records, 0-100, two decimals. 2026-11-30: null for an empty table: nothing was measured, so the
	 * rule reads Not run instead of a perfect score.
	 */
	public static BigDecimal score(final long pEvaluated, final long pFailed)
	{
		if (pEvaluated <= 0)
		{
			return null;
		}
		final long passed = Math.max(0L, pEvaluated - pFailed);
		return BigDecimal.valueOf(passed).multiply(BigDecimal.valueOf(100)).divide(BigDecimal.valueOf(pEvaluated), 2, RoundingMode.HALF_UP);
	}

	/** GOOD at or above the target, ACCEPTABLE at or above the acceptable threshold, BAD below; NOT_RUN without a score. */
	public static String status(final BigDecimal pScore, final Integer pTarget, final Integer pAcceptable)
	{
		if (pScore == null)
		{
			return "NOT_RUN";
		}
		final int target = pTarget == null ? 95 : pTarget.intValue();
		final int acceptable = pAcceptable == null ? Math.min(80, target) : Math.min(pAcceptable.intValue(), target);
		if (pScore.compareTo(BigDecimal.valueOf(target)) >= 0)
		{
			return "GOOD";
		}
		return pScore.compareTo(BigDecimal.valueOf(acceptable)) >= 0 ? "ACCEPTABLE" : "BAD";
	}

	/** Weight of a rule in a rollup: low 1, medium 2, high 3, critical 5. */
	public static int weight(final String pCriticality)
	{
		if ("CRITICAL".equals(pCriticality))
		{
			return 5;
		}
		if ("HIGH".equals(pCriticality))
		{
			return 3;
		}
		if ("LOW".equals(pCriticality))
		{
			return 1;
		}
		return 2;
	}

	/** One scored rule in a rollup. */
	public static final class Scored
	{
		public final BigDecimal score;
		public final String criticality;
		public final String dimension;
		public final String status;

		public Scored(final BigDecimal pScore, final String pCriticality, final String pDimension, final String pStatus)
		{
			this.score = pScore;
			this.criticality = pCriticality;
			this.dimension = pDimension;
			this.status = pStatus;
		}
	}

	/** A score with its breakdown: weighted overall score, status, rule count, weighted score per dimension. */
	public static final class Rollup
	{
		public final BigDecimal score;
		public final String status;
		public final int rules;
		public final Map<String, BigDecimal> dimensions;

		Rollup(final BigDecimal pScore, final String pStatus, final int pRules, final Map<String, BigDecimal> pDimensions)
		{
			this.score = pScore;
			this.status = pStatus;
			this.rules = pRules;
			this.dimensions = pDimensions;
		}

		/** {"COMPLETENESS":98.5,...} in the order dimensions were first met. */
		public String dimensionsJson()
		{
			final StringBuilder b = new StringBuilder("{");
			for (final Map.Entry<String, BigDecimal> e : this.dimensions.entrySet())
			{
				if (b.length() > 1)
				{
					b.append(',');
				}
				b.append('"').append(e.getKey().replace("\"", "")).append("\":").append(e.getValue().toPlainString());
			}
			return b.append('}').toString();
		}
	}

	/**
	 * Weighted average of the rules that have a score. The status is the worst status of the rules that weigh at least
	 * a high rule (a failing low rule lowers the score, it does not turn the asset red); NOT_RUN when no rule has a score.
	 */
	public static Rollup rollup(final Collection<Scored> pRules)
	{
		BigDecimal sum = BigDecimal.ZERO;
		long weights = 0;
		int counted = 0;
		final Map<String, BigDecimal[]> byDimension = new LinkedHashMap<String, BigDecimal[]>();
		String status = null;
		for (final Scored r : pRules)
		{
			if (r.score == null)
			{
				// 2026-11-30: a rule in error stays visible in the roll-up status instead of dropping out of it.
				// Only a rule that never had a score comes here: a run in error keeps the last measured one (keepsLastScore).
				if ("ERROR".equals(r.status))
				{
					status = DQEvaluation.worse(status, "ERROR");
				}
				continue;
			}
			counted++;
			final int w = DQEvaluation.weight(r.criticality);
			sum = sum.add(r.score.multiply(BigDecimal.valueOf(w)));
			weights += w;
			final String dim = r.dimension == null ? "OTHER" : r.dimension;
			BigDecimal[] acc = byDimension.get(dim);
			if (acc == null)
			{
				acc = new BigDecimal[] { BigDecimal.ZERO, BigDecimal.ZERO };
				byDimension.put(dim, acc);
			}
			acc[0] = acc[0].add(r.score.multiply(BigDecimal.valueOf(w)));
			acc[1] = acc[1].add(BigDecimal.valueOf(w));
			final String s = w >= 3 ? r.status : ("BAD".equals(r.status) ? "ACCEPTABLE" : r.status);
			status = DQEvaluation.worse(status, s);
		}
		if (counted == 0)
		{
			return new Rollup(null, "ERROR".equals(status) ? "ERROR" : "NOT_RUN", 0, new LinkedHashMap<String, BigDecimal>());
		}
		final Map<String, BigDecimal> dims = new LinkedHashMap<String, BigDecimal>();
		for (final Map.Entry<String, BigDecimal[]> e : byDimension.entrySet())
		{
			dims.put(e.getKey(), e.getValue()[0].divide(e.getValue()[1], 2, RoundingMode.HALF_UP));
		}
		return new Rollup(sum.divide(BigDecimal.valueOf(weights), 2, RoundingMode.HALF_UP), status == null ? "GOOD" : status, counted, dims);
	}

	/**
	 * Pure: whether a run leaves the rule's last measured score in place. True for a run that failed (ERROR): the rule keeps its last
	 * known score, so a roll-up does not rise because a failing rule stopped being measurable. False for a measured run, and for a rule
	 * that cannot be measured at all (NOT_RUN), which has no score.
	 */
	public static boolean keepsLastScore(final boolean pError, final boolean pNotMeasurable)
	{
		return pError && !pNotMeasurable;
	}

	private static final List<String> SEVERITY = java.util.Arrays.asList("GOOD", "NOT_RUN", "ACCEPTABLE", "ERROR", "BAD");

	/** The worse of two statuses (BAD worst, GOOD best). */
	public static String worse(final String pA, final String pB)
	{
		if (pA == null)
		{
			return pB;
		}
		if (pB == null)
		{
			return pA;
		}
		return SEVERITY.indexOf(pA) >= SEVERITY.indexOf(pB) ? pA : pB;
	}

	/** The dimension a rule type measures when nobody says otherwise. */
	public static String defaultDimension(final String pRuleType)
	{
		final String t = pRuleType == null ? "" : pRuleType.toUpperCase(Locale.ENGLISH);
		if ("NOT_NULL".equals(t))
		{
			return "COMPLETENESS";
		}
		if ("UNIQUE".equals(t))
		{
			return "UNIQUENESS";
		}
		if ("FORMAT_REGEX".equals(t) || "STRING_MAX_LENGTH".equals(t) || "STRING_MIN_LENGTH".equals(t))
		{
			return "CONFORMITY";
		}
		if ("REFERENCE_CHECK".equals(t) || "CROSS_FIELD".equals(t))
		{
			return "CONSISTENCY";
		}
		if ("FRESHNESS".equals(t))
		{
			return "TIMELINESS";
		}
		return "VALIDITY";
	}

	static boolean compare(final Object pA, final Object pB, final String pOperator)
	{
		if (pA == null || pB == null)
		{
			return true;
		}
		final int c;
		if (pA instanceof Date && pB instanceof Date)
		{
			c = ((Date) pA).compareTo((Date) pB);
		}
		else
		{
			final BigDecimal a = DQEvaluation.number(DQEvaluation.text(pA)), b = DQEvaluation.number(DQEvaluation.text(pB));
			c = a != null && b != null ? a.compareTo(b) : DQEvaluation.text(pA).compareTo(DQEvaluation.text(pB));
		}
		final String op = pOperator.trim();
		if ("<".equals(op))
		{
			return c < 0;
		}
		if ("<=".equals(op))
		{
			return c <= 0;
		}
		if (">".equals(op))
		{
			return c > 0;
		}
		if (">=".equals(op))
		{
			return c >= 0;
		}
		if ("!=".equals(op) || "<>".equals(op))
		{
			return c != 0;
		}
		return c == 0;
	}

	static String text(final Object pValue)
	{
		if (pValue == null)
		{
			return null;
		}
		final String s = pValue instanceof BigDecimal ? ((BigDecimal) pValue).toPlainString() : String.valueOf(pValue);
		return s.trim().isEmpty() ? null : s;
	}

	static BigDecimal number(final String pText)
	{
		if (pText == null)
		{
			return null;
		}
		try
		{
			return new BigDecimal(pText.trim());
		}
		catch (final NumberFormatException notNumber)
		{
			return null;
		}
	}

	private static String trim(final String pText)
	{
		return pText == null || pText.trim().isEmpty() ? null : pText.trim();
	}
}
