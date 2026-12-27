#pragma once
#include <QObject>
#include <QVariantMap>
#include <QHash>
#include <QTimer>
#include <QDBusVariant>
#include <QUrl>

struct Engine;

class Backend final : public QObject {
    Q_OBJECT
    Q_PROPERTY(QVariantMap state READ state NOTIFY stateChanged)
    Q_PROPERTY(int activeCount READ activeCount NOTIFY jobsChanged)
    Q_PROPERTY(QVariantMap colors READ colors NOTIFY colorsChanged)
    Q_PROPERTY(bool systemDark READ systemDark NOTIFY colorsChanged)
    Q_PROPERTY(QString language READ language NOTIFY languageChanged)
    Q_PROPERTY(QString startupError READ startupError CONSTANT)

public:
    explicit Backend(QObject *parent = nullptr);
    ~Backend() override;
    QVariantMap state() const { return m_state; }
    const QVariantList &jobs() const { return m_jobs; }
    qint64 recentAfter() const;
    int activeCount() const;
    QVariantMap colors() const { return m_colors; }
    bool systemDark() const;
    QString language() const;
    QString startupError() const { return m_startupError; }

    Q_INVOKABLE QVariantMap invoke(const QVariantMap &request);
    Q_INVOKABLE QVariantMap job(qint64 id) const;
    Q_INVOKABLE void pasteLink();
    Q_INVOKABLE void copyLink(const QString &text);
    Q_INVOKABLE void openPath(const QString &path);
    Q_INVOKABLE void showFile(const QString &path);
    Q_INVOKABLE void trashFile(qint64 id, const QString &path);
    Q_INVOKABLE void chooseWallpaper(const QUrl &url);
    Q_INVOKABLE QString localPath(const QUrl &url) const;
    Q_INVOKABLE QString bytes(double value) const;
    Q_INVOKABLE QString duration(double seconds) const;

signals:
    void stateChanged();
    void jobsChanged();
    void languageChanged();
    void colorsChanged();
    void pasted(const QString &text);
    void operationError(const QString &message);

private slots:
    void refresh();
    void appearanceChanged(const QString &nameSpace, const QString &key, const QDBusVariant &value);

private:
    QVariantMap call(const QVariantMap &request) const;
    void updateColors();
    QString systemAccent() const;
    Engine *m_engine = nullptr;
    QVariantMap m_state;
    quint64 m_revision = 0;
    QVariantList m_jobs;
    QHash<qint64, qsizetype> m_jobRows;
    QVariantMap m_colors;
    QString m_startupError;
    QTimer m_timer;
    QString m_portalAccent;
    int m_portalScheme = 0;
};
