// Screen 2 — Patient vaccination history (Swiss Impfausweis style)

function PatientDetail({ patientId, onBack, onAddVaccination, justAdded, onVaccinationCreated, onExportVaccination, onEditVaccination, justCorrected, vaccinationsStamp }) {
  const t = useT();
  const { patients } = window.AppData;
  const patient = (patients || []).find((p) => p.id === patientId);
  const [records, setRecords] = useState([]);
  const [logEntries, setLogEntries] = useState([]);
  const [logLoading, setLogLoading] = useState(true);
  const [vaxLoading, setVaxLoading] = useState(true);
  const [importDone, setImportDone] = useState(false);
  const [failure, setFailure] = useState(null);

  const showFailure = (titleKey, error) => setFailure({ titleKey, error });
  const formatArtefact = (artefact) => {
    if (artefact == null || artefact === '') return '-';
    try {
      const value = typeof artefact === 'string' ? JSON.parse(artefact) : artefact;
      return JSON.stringify(value, null, 2);
    } catch {
      return String(artefact);
    }
  };

  const loadVaccinations = () => {
    setVaxLoading(true);
    DataService.fetchVaccinations(patientId)
      .then((apiImms) => {
        setRecords(apiImms.map((r) => DataService.transformVaccination(r)));
        setVaxLoading(false);
      })
      .catch((err) => {
        console.warn('Immunisierungs-API nicht erreichbar:', err);
        const fallback = (window.AppData.vaccinations || {})[patientId] || [];
        setRecords(fallback);
        setVaxLoading(false);
      });
  };

  const loadPatientLog = () => {
    setLogLoading(true);
    DataService.patientLog(patientId)
      .then((res) => res.json())
      .then((entries) => {
        setLogEntries(Array.isArray(entries) ? entries : []);
        setLogLoading(false);
      })
      .catch((err) => {
        console.warn('Patienten-Logs konnten nicht geladen werden:', err);
        setLogEntries([]);
        setLogLoading(false);
      });
  };

  useEffect(() => {
    loadVaccinations();
  }, [patientId]);

  useEffect(() => {
    loadPatientLog();
  }, [patientId]);

  // Sync browser back button with the in-app back navigation
  useEffect(() => {
    history.pushState({ patientDetail: patientId }, '');
    const handlePop = () => onBack();
    window.addEventListener('popstate', handlePop);
    return () => window.removeEventListener('popstate', handlePop);
  }, [patientId]);

  // Wenn eine neue Impfung via onVaccinationCreated hinzugefügt wurde, die Liste neu laden
  useEffect(() => {
    if (justAdded && justAdded.id) {
      loadVaccinations();
      loadPatientLog();
    }
  }, [justAdded]);

  // Reload the list after a correction (or a version conflict)
  useEffect(() => {
    if (vaccinationsStamp) {
      loadVaccinations();
      loadPatientLog();
    }
  }, [vaccinationsStamp]);

  useEffect(() => {
    if (!importDone) return;
    const timer = setTimeout(() => setImportDone(false), 4000);
    return () => clearTimeout(timer);
  }, [importDone]);

  useEffect(() => {
    if (!failure) return;
    const timer = setTimeout(() => setFailure(null), failure.error?.serverMessage ? 10000 : 5000);
    return () => clearTimeout(timer);
  }, [failure]);

  const handleExportVaccination = async () => {
    try {
      const res = await DataService.exportVaccinationRecord(patientId, 'json');
      const jsonContent = await res.json();
      const blob = new Blob([JSON.stringify(jsonContent, null, 2)], { type: 'application/json' });
      const url = URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = `VaccinationRecord-${patient.lastName}-${patient.firstName}.json`;
      document.body.appendChild(a);
      a.click();
      document.body.removeChild(a);
      URL.revokeObjectURL(url);
      if (onExportVaccination) onExportVaccination(jsonContent);
    } catch (err) {
      console.error('Export fehlgeschlagen:', err);
      showFailure('detail.exportFailed', err);
    }
  };

  const handleExportPatient = async () => {
    try {
      const res = await DataService.exportPatient(patientId, 'json');
      const jsonContent = await res.json();
      const blob = new Blob([JSON.stringify(jsonContent, null, 2)], { type: 'application/json' });
      const url = URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = `Patient-${patient.lastName}-${patient.firstName}.json`;
      document.body.appendChild(a);
      a.click();
      document.body.removeChild(a);
      URL.revokeObjectURL(url);
    } catch (err) {
      console.error('Patienten-Export fehlgeschlagen:', err);
      showFailure('detail.patientExportFailed', err);
    }
  };

  const handleImportVaccination = () => {
    const input = document.createElement('input');
    input.type = 'file';
    input.accept = '.json,.xml';
    input.onchange = async (e) => {
      const file = e.target.files[0];
      if (!file) return;
      try {
        await DataService.importVaccinations(patientId, file);
        loadVaccinations();
        setImportDone(true);
      } catch (err) {
        console.error('Import fehlgeschlagen:', err);
        showFailure('detail.importFailed', err);
      }
    };
    input.click();
  };

  if (!patient) return <div className="page">{t("detail.notFound")}</div>;

  // Group by target disease, sort chronologically within group.
  const groups = useMemo(() => {
    const map = new Map();
    for (const r of records) {
      if (!map.has(r.disease)) map.set(r.disease, []);
      map.get(r.disease).push(r);
    }
    for (const arr of map.values()) arr.sort((a, b) => a.date.localeCompare(b.date));
    const groupArr = [...map.entries()].map(([disease, items]) => ({
      disease,
      items,
      latest: items[items.length - 1].date
    }));
    groupArr.sort((a, b) => b.latest.localeCompare(a.latest));
    return groupArr;
  }, [records]);

  const stats = useMemo(() => {
    const total = records.length;
    const diseases = new Set(records.map((r) => r.disease)).size;
    const recent = records.slice().sort((a, b) => b.date.localeCompare(a.date))[0];
    return { total, diseases, recent };
  }, [records]);

  return (
    <main className="page">
      <button className="back-link" onClick={onBack} title={t("detail.back")} aria-label={t("detail.back")}>
        <Icon.Back /> {t("detail.back")}
      </button>

      {failure &&
      <div className="toast-error" role="alert">
          <div className="toast-icon"><Icon.Close /></div>
          <div>
            <div className="toast-title">{t(failure.titleKey)}</div>
            <div className="toast-sub">
              {failure.error?.serverMessage || t("detail.tryAgainLater")}
            </div>
          </div>
        </div>
      }

      {importDone &&
      <div className="toast-success">
          <div className="toast-icon"><Icon.Check /></div>
          <div>
            <div className="toast-title">{t("detail.importedTitle")}</div>
            <div className="toast-sub">{t("detail.importedText")}</div>
          </div>
        </div>
      }

      {justAdded && justAdded._addedId &&
      <div className="toast-success">
          <div className="toast-icon"><Icon.Check /></div>
          <div>
            <div className="toast-title">{t("detail.addedTitle")}</div>
            <div className="toast-sub">
              {t("detail.addedText", { vaccine: justAdded.vaccine, date: formatDate(justAdded.date, { short: true }) })}
            </div>
          </div>
        </div>
      }

      {justCorrected &&
      <div className="toast-success">
          <div className="toast-icon"><Icon.Check /></div>
          <div>
            <div className="toast-title">{t("detail.correctedTitle")}</div>
            <div className="toast-sub">
              {t("detail.correctedText", { vaccine: justCorrected.vaccine, date: formatDate(justCorrected.date, { short: true }) })}
            </div>
          </div>
        </div>
      }

      <section className="patient-hero">
        <div className="patient-hero-left">
          <PatientAvatar patient={patient} size={64} />
          <div>
            <div className="patient-name-line">
              <div className="patient-name-container">
                <h1 className="patient-name">{patient.lastName}, {patient.firstName}</h1>
              </div>
              <div className="patient-export-container">
                <button className="btn btn-primary" onClick={handleExportPatient} title={t("detail.exportPatient")} aria-label={t("detail.exportPatient")}><Icon.Download /></button>
              </div>
            </div>
            <div className="patient-meta">
              <span><Icon.Cake /> {formatDate(patient.dob, { short: true })} <em className="muted">·</em> {t("common.years", { count: patient.age ?? calcAge(patient.dob) })} <em className="muted">·</em> {t("sex." + patient.sex)}</span>
              <span><Icon.Pin /> {patient.address}</span>
              <span><Icon.Mail /> {patient.email}</span>
              <span><Icon.Phone /> <span className="tnum">{patient.phone}</span></span>
              <span><Icon.User /> {t("detail.ahv")} <span className="mono">{formatAhv(patient.ahv)}</span></span>
              <span>
                <Icon.User /> ID <span className="mono">{patient.id}</span>
                <button
                  className="copy-id-btn"
                  title={t("detail.copyId")}
                  aria-label={t("detail.copyId")}
                  onClick={() => navigator.clipboard.writeText(patient.id)}
                ><Icon.Copy /></button>
              </span>
            </div>
          </div>
        </div>

        <div className="patient-hero-right">
          <div className="hero-stat-naked">
            <div className="hero-stat-value tnum">{stats.total}</div>
            <div className="hero-stat-label">{t("detail.totalVaccinations")}</div>
          </div>
        </div>
      </section>



      <div className="detail-actions">
        <div className="detail-actions-head">
          <div className="detail-actions-title">
            <h2 className="section-title">{t("detail.vaccinationRecord")}</h2>
          </div>
          <div className="detail-actions-right">
            <button className="btn btn-primary" onClick={handleImportVaccination} disabled={records.length > 0} title={t("detail.importRecord")} aria-label={t("detail.importRecord")}><Icon.Upload /></button>
            <button className="btn btn-primary" onClick={handleExportVaccination} disabled={records.length === 0} title={t("detail.exportRecord")} aria-label={t("detail.exportRecord")}><Icon.Download /></button>
            <button className="btn btn-primary" onClick={onAddVaccination} title={t("detail.addVaccination")} aria-label={t("detail.addVaccination")}><Icon.Plus /></button>
          </div>
        </div>

        <details className="patient-log-collapsible">
          <summary>
            {t("detail.logTitle")} {logLoading ? t("detail.logLoadingSuffix") : `(${logEntries.length})`}
          </summary>
          <div className="patient-log-content">
            {logLoading && <div className="patient-log-empty">{t("detail.logLoading")}</div>}
            {!logLoading && logEntries.length === 0 && <div className="patient-log-empty">{t("detail.logEmpty")}</div>}
            {!logLoading && logEntries.length > 0 &&
              <ul className="patient-log-list">
                {logEntries.map((entry, idx) => (
                  <li key={`${entry.artefactType || 'entry'}-${idx}`} className="patient-log-item">
                    <div className="patient-log-type">{entry.artefactType || t("detail.logUnknownType")}</div>
                    <div className="patient-log-timestamp">{entry.dateTime ? formatDateTime(entry.dateTime) : '-'}</div>
                    <details className="patient-log-artefact-collapsible">
                      <summary>{t("detail.logShowArtefact")}</summary>
                      <pre className="patient-log-artefact">{formatArtefact(entry.artefact)}</pre>
                    </details>
                  </li>
                ))}
              </ul>
            }
          </div>
        </details>
      </div>

      {vaxLoading &&
      <div className="card" style={{ padding: 32, textAlign: 'center', color: 'var(--text-3)' }}>
          {t("detail.loadingVaccinations")}
        </div>
      }

      {!vaxLoading &&
      <div className="vax-groups">
          {groups.map((g) =>
          <VaccinationGroup key={g.disease} group={g} justAddedId={justAdded?._addedId} onEdit={onEditVaccination} />
          )}
          {groups.length === 0 &&
          <div className="card" style={{ padding: 32, textAlign: 'center', color: 'var(--text-3)' }}>
              {t("detail.noVaccinations")}
            </div>
          }
        </div>
      }
    </main>);

}

function VaccinationGroup({ group, justAddedId, onEdit }) {
  const t = useT();
  return (
    <section className="vax-group card">
      <header className="vax-group-head">
        <div className="vax-group-title-wrap">
          <div className="vax-target-icon"><Icon.Syringe /></div>
          <div>
            <div className="vax-group-title">{t("disease." + group.disease)}</div>
            <div className="vax-group-meta">
              {t("group.entries", { count: group.items.length })}
              {" · "}{t("group.lastDose", { date: formatDate(group.latest, { short: true }) })}
            </div>
          </div>
        </div>
        <span className="badge badge-accent"><Icon.Check /> {t("group.protected")}</span>
      </header>

      <ol className="vax-timeline">
        {group.items.map((r, i) => {
          const doseLabel = r.doseNumber === 'Booster'
            ? t("group.booster")
            : (r.doseNumber && r.seriesDoses)
              ? t("group.doseOfSeries", { number: r.doseNumber, total: r.seriesDoses })
              : r.dose;
          return (
            <li key={r.id} className={"vax-entry" + (justAddedId === r.id ? " is-new" : "")}>
              <div className="vax-tl-dot" aria-hidden="true" />
              <div className="vax-entry-card">
                <div className="vax-entry-main">
                  <div className="vax-entry-headline">
                    <span className="vax-vaccine">{r.vaccine}</span>
                    <span className="vax-dose-pill">{doseLabel}</span>
                    {justAddedId === r.id && <span className="badge badge-success">{t("group.new")}</span>}
                    {r.corrected && <span className="badge badge-neutral">{r.lastUpdated ? t("group.correctedOn", { date: formatDate(r.lastUpdated, { short: true }) }) : t("group.corrected")}</span>}
                  </div>
                  <div className="vax-entry-meta-row">
                    <span><b className="tnum">{formatDate(r.date)}</b></span>
                    <span className="dot">·</span>
                    <span>{r.manufacturer}</span>
                    <span className="dot">·</span>
                    <span>{t("group.batch")} <span className="mono">{r.batch}</span></span>
                  </div>
                  <div className="vax-entry-meta-row sub">
                    <span>{r.route}</span>
                    <span className="dot">·</span>
                    <span>{r.site}</span>
                    {r.note && <><span className="dot">·</span><span>{r.note}</span></>}
                  </div>
                  {r.vaccinationReason && (
                    <div className="vax-entry-meta-row reason" style={{ fontStyle: 'italic', color: 'var(--primary)', marginTop: 4 }}>
                      {t("group.reason", { reason: reasonLabel(t, r.vaccinationReason) })}
                    </div>
                  )}
                </div>
                <div className="vax-entry-side">
                  <div className="vax-entry-doc">{r.practitioner?.doctorName || 'Dr. S. Müller'}</div>
                  <div className="vax-entry-gln mono">{r.practitioner ? 'GLN ' + r.practitioner.gln?.slice(0, 4) + '…' + r.practitioner.gln?.slice(-4) : 'GLN 7601…3456'}</div>
                  {/* only entries with a version can be corrected */}
                  {onEdit && r.version &&
                    <button className="btn btn-sm vax-entry-edit" onClick={() => onEdit(r)}>{t("group.edit")}</button>
                  }
                </div>
              </div>
            </li>
          );
        })}
      </ol>
    </section>);

}

window.PatientDetail = PatientDetail;
