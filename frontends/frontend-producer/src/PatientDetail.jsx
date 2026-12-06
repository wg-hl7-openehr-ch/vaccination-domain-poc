// Screen 2 — Patient vaccination history (Swiss Impfausweis style)

function PatientDetail({ patientId, onBack, onAddVaccination, justAdded, onVaccinationCreated, onExportVaccination, onEditVaccination, justCorrected, vaccinationsStamp, onMarkEnteredInError, justMarked }) {
  const { patients } = window.AppData;
  const patient = (patients || []).find((p) => p.id === patientId);
  const [records, setRecords] = useState([]);
  const [logEntries, setLogEntries] = useState([]);
  const [logLoading, setLogLoading] = useState(true);
  const [vaxLoading, setVaxLoading] = useState(true);
  const [importDone, setImportDone] = useState(false);
  const [errorMsg, setErrorMsg] = useState(null);

  const showError = (msg) => setErrorMsg(msg);
  const formatArtefact = (artefact) => {
    if (artefact == null || artefact === '') return '-';
    try {
      const value = typeof artefact === 'string' ? JSON.parse(artefact) : artefact;
      return JSON.stringify(value, null, 2);
    } catch {
      return String(artefact);
    }
  };

  const formatLogDateTime = (value) => {
    if (!value) return '-';
    const dt = new Date(value);
    if (Number.isNaN(dt.getTime())) return formatDate(value);
    return dt.toLocaleString('de-CH', {
      day: '2-digit',
      month: '2-digit',
      year: 'numeric',
      hour: '2-digit',
      minute: '2-digit',
      second: '2-digit'
    });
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

  // Nach einer Korrektur oder Markierung (oder einem Versionskonflikt) die Liste neu laden
  useEffect(() => {
    if (vaccinationsStamp) {
      loadVaccinations();
      loadPatientLog();
    }
  }, [vaccinationsStamp]);

  useEffect(() => {
    if (!importDone) return;
    const t = setTimeout(() => setImportDone(false), 4000);
    return () => clearTimeout(t);
  }, [importDone]);

  useEffect(() => {
    if (!errorMsg) return;
    const t = setTimeout(() => setErrorMsg(null), 5000);
    return () => clearTimeout(t);
  }, [errorMsg]);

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
      showError('Export fehlgeschlagen: ' + (err.message || err));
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
      showError('Patienten-Export fehlgeschlagen: ' + (err.message || err));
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
        showError('Import fehlgeschlagen: ' + (err.message || err));
      }
    };
    input.click();
  };

  if (!patient) return <div className="page">Patient:in nicht gefunden.</div>;

  // Als Fehler markierte Einträge werden angezeigt, zählen aber nirgends mit.
  const liveRecords = useMemo(() => records.filter((r) => !r.enteredInError), [records]);

  // Group by target disease, sort chronologically within group.
  const groups = useMemo(() => {
    const map = new Map();
    for (const r of records) {
      if (!map.has(r.disease)) map.set(r.disease, []);
      map.get(r.disease).push(r);
    }
    for (const arr of map.values()) arr.sort((a, b) => a.date.localeCompare(b.date));
    const groupArr = [...map.entries()].map(([disease, items]) => {
      const live = items.filter((r) => !r.enteredInError);
      return {
        disease,
        items,
        liveCount: live.length,
        markedCount: items.length - live.length,
        // null, wenn alle Einträge der Gruppe als Fehler markiert sind
        latest: live.length > 0 ? live[live.length - 1].date : null,
        sortKey: (live.length > 0 ? live : items)[(live.length > 0 ? live : items).length - 1].date
      };
    });
    // Gruppen mit gültigen Einträgen zuerst, jeweils die jüngste oben
    groupArr.sort((a, b) => (a.latest === null) - (b.latest === null) || b.sortKey.localeCompare(a.sortKey));
    return groupArr;
  }, [records]);

  const stats = useMemo(() => {
    const total = liveRecords.length;
    const diseases = new Set(liveRecords.map((r) => r.disease)).size;
    const recent = liveRecords.slice().sort((a, b) => b.date.localeCompare(a.date))[0];
    return { total, diseases, recent };
  }, [liveRecords]);

  return (
    <main className="page">
      <button className="back-link" onClick={onBack} title="Zurück zur Patient:innenliste" aria-label="Zurück zur Patient:innenliste">
        <Icon.Back /> Zurück zur Patient:innenliste
      </button>

      {errorMsg &&
      <div className="toast-error">
          <div className="toast-icon"><Icon.Close /></div>
          <div>
            <div className="toast-title">Fehler</div>
            <div className="toast-sub">{errorMsg}</div>
          </div>
        </div>
      }

      {importDone &&
      <div className="toast-success">
          <div className="toast-icon"><Icon.Check /></div>
          <div>
            <div className="toast-title">Impfausweis importiert</div>
            <div className="toast-sub">Die Impfungen wurden erfolgreich importiert.</div>
          </div>
        </div>
      }

      {justAdded && justAdded._addedId &&
      <div className="toast-success">
          <div className="toast-icon"><Icon.Check /></div>
          <div>
            <div className="toast-title">Impfung erfasst</div>
            <div className="toast-sub">
              {justAdded.vaccine} · {formatDate(justAdded.date, { short: true })} wurde dem Dossier hinzugefügt.
            </div>
          </div>
        </div>
      }

      {justCorrected &&
      <div className="toast-success">
          <div className="toast-icon"><Icon.Check /></div>
          <div>
            <div className="toast-title">Impfung korrigiert</div>
            <div className="toast-sub">
              {justCorrected.vaccine} · {formatDate(justCorrected.date, { short: true })} wurde als neue Version gespeichert.
            </div>
          </div>
        </div>
      }

      {justMarked &&
      <div className="toast-success">
          <div className="toast-icon"><Icon.Check /></div>
          <div>
            <div className="toast-title">Impfung als Fehler markiert</div>
            <div className="toast-sub">
              {justMarked.vaccine} · {formatDate(justMarked.date, { short: true })} erscheint nicht mehr im Impfausweis.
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
                <button className="btn btn-primary" onClick={handleExportPatient} title="Patient export" aria-label="Patient export"><Icon.Download /></button>
              </div>
            </div>
            <div className="patient-meta">
              <span><Icon.Cake /> {formatDate(patient.dob, { short: true })} <em className="muted">·</em> {patient.age ?? calcAge(patient.dob)} Jahre <em className="muted">·</em> {patient.sex === "F" ? "weiblich" : "männlich"}</span>
              <span><Icon.Pin /> {patient.address}</span>
              <span><Icon.Mail /> {patient.email}</span>
              <span><Icon.Phone /> <span className="tnum">{patient.phone}</span></span>
              <span><Icon.User /> AHV <span className="mono">{formatAhv(patient.ahv)}</span></span>
              <span>
                <Icon.User /> ID <span className="mono">{patient.id}</span>
                <button
                  className="copy-id-btn"
                  title="ID kopieren"
                  aria-label="ID kopieren"
                  onClick={() => navigator.clipboard.writeText(patient.id)}
                ><Icon.Copy /></button>
              </span>
            </div>
          </div>
        </div>

        <div className="patient-hero-right">
          <div className="hero-stat-naked">
            <div className="hero-stat-value tnum">{stats.total}</div>
            <div className="hero-stat-label">Impfungen total</div>
          </div>
        </div>
      </section>



      <div className="detail-actions">
        <div className="detail-actions-head">
          <div className="detail-actions-title">
            <h2 className="section-title">Impfausweis</h2>
          </div>
          <div className="detail-actions-right">
            <button className="btn btn-primary" onClick={handleImportVaccination} disabled={liveRecords.length > 0} title="Impfausweis importieren" aria-label="Impfausweis importieren"><Icon.Upload /></button>
            <button className="btn btn-primary" onClick={handleExportVaccination} disabled={liveRecords.length === 0} title="Impfausweis exportieren" aria-label="Impfausweis exportieren"><Icon.Download /></button>
            <button className="btn btn-primary" onClick={onAddVaccination} title="Neue Impfung erfassen" aria-label="Neue Impfung erfassen"><Icon.Plus /></button>
          </div>
        </div>

        <details className="patient-log-collapsible">
          <summary>
            Patienten Artefact Log {logLoading ? '(laedt …)' : `(${logEntries.length})`}
          </summary>
          <div className="patient-log-content">
            {logLoading && <div className="patient-log-empty">Logeintraege werden geladen …</div>}
            {!logLoading && logEntries.length === 0 && <div className="patient-log-empty">Keine Logeintraege vorhanden.</div>}
            {!logLoading && logEntries.length > 0 &&
              <ul className="patient-log-list">
                {logEntries.map((entry, idx) => (
                  <li key={`${entry.artefactType || 'entry'}-${idx}`} className="patient-log-item">
                    <div className="patient-log-type">{entry.artefactType || 'Unbekannt'}</div>
                    <div className="patient-log-timestamp">{formatLogDateTime(entry.dateTime)}</div>
                    <details className="patient-log-artefact-collapsible">
                      <summary>Artefakt anzeigen</summary>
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
          Impfungen werden geladen …
        </div>
      }

      {!vaxLoading &&
      <div className="vax-groups">
          {groups.map((g) =>
          <VaccinationGroup key={g.disease} group={g} justAddedId={justAdded?._addedId} onEdit={onEditVaccination} onMarkEnteredInError={onMarkEnteredInError} />
          )}
          {groups.length === 0 &&
          <div className="card" style={{ padding: 32, textAlign: 'center', color: 'var(--text-3)' }}>
              Noch keine Impfungen erfasst. Klicke auf „Neue Impfung erfassen".
            </div>
          }
        </div>
      }
    </main>);

}

function VaccinationGroup({ group, justAddedId, onEdit, onMarkEnteredInError }) {
  return (
    <section className="vax-group card">
      <header className="vax-group-head">
        <div className="vax-group-title-wrap">
          <div className="vax-target-icon"><Icon.Syringe /></div>
          <div>
            <div className="vax-group-title">{group.disease}</div>
            <div className="vax-group-meta">
              {group.liveCount} {group.liveCount === 1 ? "Eintrag" : "Einträge"}
              {group.markedCount > 0 && <>{" · "}{group.markedCount} als Fehler markiert</>}
              {group.latest && <>{" · "}letzte Dosis {formatDate(group.latest, { short: true })}</>}
            </div>
          </div>
        </div>
        {group.latest && <span className="badge badge-accent"><Icon.Check /> Geschützt</span>}
      </header>

      <ol className="vax-timeline">
        {group.items.map((r, i) => {
          const doseLabel = r.doseNumber === 'Booster'
            ? 'Booster'
            : (r.doseNumber && r.seriesDoses)
              ? `Dosis ${r.doseNumber} / ${r.seriesDoses}`
              : r.dose;
          return (
            <li key={r.id} className={"vax-entry" + (justAddedId === r.id ? " is-new" : "") + (r.enteredInError ? " is-withdrawn" : "")}>
              <div className="vax-tl-dot" aria-hidden="true" />
              <div className="vax-entry-card">
                <div className="vax-entry-main">
                  <div className="vax-entry-headline">
                    <span className="vax-vaccine">{r.vaccine}</span>
                    <span className="vax-dose-pill">{doseLabel}</span>
                    {justAddedId === r.id && <span className="badge badge-success">Neu</span>}
                    {r.corrected && !r.enteredInError && <span className="badge badge-neutral">Korrigiert am {formatDate(r.lastUpdated, { short: true })}</span>}
                    {r.enteredInError && <span className="badge badge-danger">Als Fehler markiert am {formatDate(r.lastUpdated, { short: true })}</span>}
                  </div>
                  <div className="vax-entry-meta-row">
                    <span><b className="tnum">{formatDate(r.date)}</b></span>
                    <span className="dot">·</span>
                    <span>{r.manufacturer}</span>
                    <span className="dot">·</span>
                    <span>Charge <span className="mono">{r.batch}</span></span>
                  </div>
                  <div className="vax-entry-meta-row sub">
                    <span>{r.route}</span>
                    <span className="dot">·</span>
                    <span>{r.site}</span>
                    {r.note && <><span className="dot">·</span><span>{r.note}</span></>}
                  </div>
                  {r.vaccinationReason && (
                    <div className="vax-entry-meta-row reason" style={{ fontStyle: 'italic', color: 'var(--primary)', marginTop: 4 }}>
                      Impfgrund: {r.vaccinationReason.swissLabel || r.vaccinationReason.display || r.vaccinationReason}
                    </div>
                  )}
                  {r.enteredInError &&
                    <div className="vax-entry-withdrawn-reason">Grund der Markierung: {r.enteredInErrorReason || '—'}</div>
                  }
                </div>
                {r.enteredInError
                  ? <div className="vax-entry-side">
                      {/* ein markierter Eintrag kennt keine aufgelöste Fachperson, also auch keinen Platzhalter */}
                      {r.practitioner?.doctorName && <div className="vax-entry-doc">{r.practitioner.doctorName}</div>}
                    </div>
                  : <div className="vax-entry-side">
                      <div className="vax-entry-doc">{r.practitioner?.doctorName || 'Dr. S. Müller'}</div>
                      <div className="vax-entry-gln mono">{r.practitioner ? 'GLN ' + r.practitioner.gln?.slice(0, 4) + '…' + r.practitioner.gln?.slice(-4) : 'GLN 7601…3456'}</div>
                      {/* nur Einträge mit Version lassen sich korrigieren oder als Fehler markieren */}
                      {r.version && (onEdit || onMarkEnteredInError) &&
                        <div className="vax-entry-actions">
                          {onEdit && <button className="btn btn-sm" onClick={() => onEdit(r)}>Bearbeiten</button>}
                          {onMarkEnteredInError && <button className="btn btn-sm btn-danger-ghost" onClick={() => onMarkEnteredInError(r)}>Als Fehler markieren</button>}
                        </div>
                      }
                    </div>
                }
              </div>
            </li>
          );
        })}
      </ol>
    </section>);

}

window.PatientDetail = PatientDetail;
