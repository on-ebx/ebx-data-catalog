package com.on.ebx.catalog.ebx.ui;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.ProcessWorkflows;
import com.onwbp.adaptation.Adaptation;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.ui.UIButtonSpecNavigation;
import com.orchestranetworks.ui.UIButtonSpecSubmit;
import com.orchestranetworks.ui.selection.RecordEntitySelection;
import com.orchestranetworks.userservice.UserService;
import com.orchestranetworks.userservice.UserServiceDisplayConfigurator;
import com.orchestranetworks.userservice.UserServiceEvent;
import com.orchestranetworks.userservice.UserServiceEventContext;
import com.orchestranetworks.userservice.UserServiceEventOutcome;
import com.orchestranetworks.userservice.UserServiceObjectContextBuilder;
import com.orchestranetworks.userservice.UserServicePane;
import com.orchestranetworks.userservice.UserServicePaneContext;
import com.orchestranetworks.userservice.UserServicePaneWriter;
import com.orchestranetworks.userservice.UserServiceSetupDisplayContext;
import com.orchestranetworks.userservice.UserServiceSetupObjectContext;
import com.orchestranetworks.userservice.UserServiceValidateContext;
import com.orchestranetworks.workflow.ProcessLauncher;
import com.orchestranetworks.workflow.PublishedProcessKey;
import com.orchestranetworks.workflow.ProcessInstanceKey;
import com.orchestranetworks.workflow.WorkflowEngine;

/** Native service used by a configured edit-item workflow. */
public final class GlossaryEditUserService implements UserService<RecordEntitySelection>
{
	private Adaptation dataset;
	private Adaptation term;
	private String notice;
	private boolean error;
	private java.util.Locale locale = java.util.Locale.ENGLISH;

	@Override
	public void setupObjectContext(final UserServiceSetupObjectContext<RecordEntitySelection> pContext,
		final UserServiceObjectContextBuilder pBuilder)
	{
		this.dataset = pContext.getEntitySelection().getDataset();
		this.term = pContext.getEntitySelection().getRecord();
	}

	@Override
	public void setupDisplay(final UserServiceSetupDisplayContext<RecordEntitySelection> pContext,
		final UserServiceDisplayConfigurator pConfigurator)
	{
		this.locale = pContext.getSession().getLocale();
		pConfigurator.setTitle(this.t("title"));
		final UIButtonSpecSubmit request = pConfigurator.newSubmitButton(this.t("start"), new UserServiceEvent()
		{
			@Override
			public UserServiceEventOutcome processEvent(final UserServiceEventContext pEventContext)
			{
				GlossaryEditUserService.this.launch(pEventContext.getSession());
				return null;
			}
		});
		final UIButtonSpecNavigation close = pConfigurator.newCloseButton();
		close.setAskBeforeLeavingModifiedForm(false);
		pConfigurator.setLeftButtons(request);
		pConfigurator.setRightButtons(close);
		pConfigurator.setContent(new UserServicePane()
		{
			@Override
			public void writePane(final UserServicePaneContext pPaneContext, final UserServicePaneWriter pWriter)
			{
				pWriter.add(ThemeTokens.style(pPaneContext)); // audit D-26: the colours of the perspective that displays the screen
				pWriter.add("<section class='ft-edit-request'><h2>" + FormHtml.esc(GlossaryEditUserService.this.t("heading")) + "</h2>");
				pWriter.add("<p>" + FormHtml.esc(GlossaryEditUserService.this.t("intro")) + "</p>");
				if (GlossaryEditUserService.this.notice != null)
				{
					pWriter.add("<p role='status' class='" + (GlossaryEditUserService.this.error ? "error" : "ok") + "'>"
						+ FormHtml.esc(GlossaryEditUserService.this.notice) + "</p>");
				}
				pWriter.add("</section>");
			}
		});
	}

	/** Audit D-23: a text of the screen in the user's locale. */
	String t(final String pKey, final Object... pArgs)
	{
		return Messages.get(GlossaryEditUserService.class, this.locale, "glossaryEdit." + pKey, pArgs);
	}

	private void launch(final Session pSession)
	{
		final String publication = System.getProperty("ebx.catalog.glossaryEditWorkflow", "").trim();
		if (publication.isEmpty())
		{
			this.error = true;
			this.notice = this.t("notConfigured");
			return;
		}
		if (this.dataset == null || this.term == null)
		{
			this.error = true;
			this.notice = this.t("gone");
			return;
		}
		// rule of 2026-10-14: EBX's launch right on the publication, the same as its own workflow launcher
		if (!com.on.ebx.catalog.ebx.FieldAccess.of(pSession).mayLaunch(this.dataset.getHome().getRepository(), publication))
		{
			this.error = true;
			this.notice = this.t("failed", "not authorized to launch " + publication);
			return;
		}
		try
		{
			final WorkflowEngine engine = WorkflowEngine.getFromRepository(this.dataset.getHome().getRepository(), pSession);
			final ProcessLauncher launcher = engine.getProcessLauncher(PublishedProcessKey.forName(publication));
			ProcessWorkflows.input(launcher, "dataspace", this.dataset.getHome().getKey().format());
			ProcessWorkflows.input(launcher, "dataset", this.dataset.getContainer().getAdaptationName().getStringName());
			ProcessWorkflows.input(launcher, "xpath", FormHtml.predicate(this.term));
			ProcessWorkflows.input(launcher, "record", FormHtml.predicate(this.term));
			ProcessWorkflows.input(launcher, "termCode", String.valueOf(this.term.get(CatalogPaths.GlossaryTerm.CODE)));
			ProcessWorkflows.input(launcher, "termLabel", String.valueOf(this.term.get(CatalogPaths.GlossaryTerm.LABEL)));
			ProcessWorkflows.input(launcher, "requester", pSession.getUserReference().format());
			final ProcessInstanceKey key = launcher.launchProcess();
			this.error = false;
			this.notice = key == null ? this.t("started") : this.t("startedKey", key.format());
		}
		catch (final OperationException ex)
		{
			this.error = true;
			this.notice = this.t("failed", String.valueOf(ex.getMessage()));
		}
		catch (final RuntimeException ex)
		{
			this.error = true;
			this.notice = this.t("unavailable", String.valueOf(ex.getMessage()));
		}
	}

	@Override
	public void validate(final UserServiceValidateContext<RecordEntitySelection> pContext)
	{
		// The workflow, not this service, validates the edit payload.
	}

	@Override
	public com.orchestranetworks.userservice.UserServiceEventOutcome processEventOutcome(
		final com.orchestranetworks.userservice.UserServiceProcessEventOutcomeContext<RecordEntitySelection> pContext,
		final com.orchestranetworks.userservice.UserServiceEventOutcome pOutcome)
	{
		return pOutcome;
	}
}
