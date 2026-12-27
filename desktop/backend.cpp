#include "backend.h"
#include <QClipboard>
#include <QColor>
#include <QCoreApplication>
#include <QDBusConnection>
#include <QDBusArgument>
#include <QDBusInterface>
#include <QDBusReply>
#include <QDBusPendingCallWatcher>
#include <QFile>
#include <QLocale>
#include <QDesktopServices>
#include <QDir>
#include <QFileInfo>
#include <QGuiApplication>
#include <QImage>
#include <QJsonDocument>
#include <QPalette>
#include <QStandardPaths>
#include <QStyleHints>
#include <algorithm>
#include <utility>

extern "C" {
Engine *zuwwiks_open(const char *, char **);
char *zuwwiks_request(const Engine *, const char *);
void zuwwiks_free(char *);
void zuwwiks_close(Engine *);
}

namespace {
QString executable(const QString &name)
{
    return QStandardPaths::findExecutable(name);
}

QVariantMap portalRead(const QString &key)
{
    QDBusInterface portal("org.freedesktop.portal.Desktop", "/org/freedesktop/portal/desktop",
                          "org.freedesktop.portal.Settings");
    portal.setTimeout(500);
    const QDBusReply<QDBusVariant> reply = portal.call("Read", "org.freedesktop.appearance", key);
    if (!reply.isValid())
        return {};
    return {{"value", reply.value().variant()}};
}
}

Backend::Backend(QObject *parent) : QObject(parent)
{
    const QString base = QStandardPaths::writableLocation(QStandardPaths::AppLocalDataLocation);
    QString output = QStandardPaths::writableLocation(QStandardPaths::DownloadLocation);
    if (output.isEmpty())
        output = QDir::homePath() + "/Downloads";
    QString engineDir = QDir(QCoreApplication::applicationDirPath()).absoluteFilePath("../share/zuwwiks-downloader");
    QString modules = engineDir + "/modules";
    if (!QFileInfo::exists(engineDir + "/worker.py")) {
        engineDir = QStringLiteral(ZUWWIKS_SOURCE_DIR) + "/engines";
        modules = QStringLiteral(ZUWWIKS_SOURCE_DIR) + "/.engines/modules";
    }
    const QString bundledPython = engineDir + "/python/bin/python3";
    QVariantMap config {
        {"data", base}, {"output", output},
        {"python", QFileInfo(bundledPython).isExecutable() ? bundledPython : QStringLiteral("python3")},
        {"script", engineDir + "/worker.py"}, {"modules", modules}
    };
    const QString ffmpegDir = engineDir + "/ffmpeg";
    if (QFileInfo(ffmpegDir + "/ffmpeg").isExecutable()) {
        config["ffmpeg"] = ffmpegDir;
        config["ffmpeg_bin"] = ffmpegDir + "/ffmpeg";
        config["environment"] = QVariantMap{{"PATH", ffmpegDir + ':' + qEnvironmentVariable("PATH")}};
    } else {
        config["ffmpeg_cache"] = QStandardPaths::writableLocation(QStandardPaths::CacheLocation) + "/ffmpeg";
        const QString ffmpeg = executable("ffmpeg");
        const QString ffprobe = executable("ffprobe");
        if (!ffmpeg.isEmpty() && !ffprobe.isEmpty()) {
            config["ffmpeg_bin"] = ffmpeg;
            if (QFileInfo(ffmpeg).path() == QFileInfo(ffprobe).path())
                config["ffmpeg"] = QFileInfo(ffmpeg).path();
        }
    }
    for (const auto &name : {QString("deno"), QString("qjs"), QString("node")}) {
        const QString path = executable(name);
        if (!path.isEmpty()) {
            config["js_runtime"] = QVariantMap{{"name", name == "qjs" ? "quickjs" : name}, {"path", path}};
            break;
        }
    }
    if (!config.contains("js_runtime")) {
        QString qjs = QDir(QCoreApplication::applicationDirPath()).absoluteFilePath("../share/zuwwiks-downloader/qjs");
        if (!QFileInfo(qjs).isExecutable())
            qjs = QStringLiteral(ZUWWIKS_SOURCE_DIR) + "/.engines/qjs";
        if (QFileInfo(qjs).isExecutable())
            config["js_runtime"] = QVariantMap{{"name", "quickjs"}, {"path", qjs}};
    }
    const QByteArray serialized = QJsonDocument::fromVariant(config).toJson(QJsonDocument::Compact);
    char *error = nullptr;
    m_engine = zuwwiks_open(serialized.constData(), &error);
    if (!m_engine) {
        m_startupError = QString::fromUtf8(error);
        zuwwiks_free(error);
    }

    m_timer.setInterval(250);
    connect(&m_timer, &QTimer::timeout, this, &Backend::refresh);
    connect(qApp->styleHints(), &QStyleHints::colorSchemeChanged, this, &Backend::updateColors);
    QDBusConnection::sessionBus().connect("org.freedesktop.portal.Desktop",
        "/org/freedesktop/portal/desktop", "org.freedesktop.portal.Settings", "SettingChanged",
        this, SLOT(appearanceChanged(QString,QString,QDBusVariant)));
    const auto scheme = portalRead("color-scheme").value("value");
    if (scheme.isValid()) appearanceChanged("org.freedesktop.appearance", "color-scheme", QDBusVariant(scheme));
    const auto accent = portalRead("accent-color").value("value");
    if (accent.isValid()) appearanceChanged("org.freedesktop.appearance", "accent-color", QDBusVariant(accent));
    refresh();
    updateColors();
}

Backend::~Backend()
{
    zuwwiks_close(m_engine);
}

QVariantMap Backend::call(const QVariantMap &request) const
{
    if (!m_engine)
        return {{"ok", false}, {"error", m_startupError}};
    const auto json = QJsonDocument::fromVariant(request).toJson(QJsonDocument::Compact);
    char *response = zuwwiks_request(m_engine, json.constData());
    const auto decoded = QJsonDocument::fromJson(QByteArray(response)).toVariant().toMap();
    zuwwiks_free(response);
    return decoded;
}

QVariantMap Backend::invoke(const QVariantMap &request)
{
    const auto response = call(request);
    if (!response.value("ok").toBool())
        emit operationError(response.value("error").toString());
    refresh();
    if (request.value("op") == "settings")
        updateColors();
    return response;
}

QVariantMap Backend::job(qint64 id) const
{
    const auto row = m_jobRows.value(id, -1);
    return row < 0 ? QVariantMap{} : m_jobs.at(row).toMap();
}

qint64 Backend::recentAfter() const
{
    return m_state.value("settings").toMap().value("recent_after").toLongLong();
}

int Backend::activeCount() const
{
    return int(std::count_if(m_jobs.cbegin(), m_jobs.cend(), [](const QVariant &job) {
        const QString status = job.toMap().value("status").toString();
        return status == "queued" || status == "downloading" || status == "processing";
    }));
}

void Backend::refresh()
{
    auto response = call({{"op", "snapshot"}, {"since", m_revision}, {"incremental", true}});
    if (!response.value("ok").toBool()) return;
    auto state = response.value("value").toMap();
    if (state.isEmpty()) return;
    const auto revision = state.take("revision").toULongLong();
    if (m_revision != revision) {
        m_revision = revision;
        const QString previousLanguage = language();
        const QString previousError = m_state.value("error").toString();
        const auto previousRecent = recentAfter();
        const bool partial = state.take("partial_jobs").toBool();
        auto updates = state.take("jobs").toList();
        if (!state.contains("probe")) state.insert("probe", m_state.value("probe"));
        if (!state.contains("settings")) state.insert("settings", m_state.value("settings"));
        const bool jobsUpdated = !partial || !updates.isEmpty();
        if (partial) {
            for (const auto &job : std::as_const(updates)) {
                const auto row = m_jobRows.value(job.toMap().value("id").toLongLong(), -1);
                if (row >= 0) m_jobs[row] = job;
            }
        } else {
            m_jobs = std::move(updates);
            m_jobRows.clear();
            for (qsizetype row = 0; row < m_jobs.size(); ++row)
                m_jobRows.insert(m_jobs.at(row).toMap().value("id").toLongLong(), row);
        }
        const bool stateUpdated = m_state != state;
        if (stateUpdated) m_state = std::move(state);
        if (jobsUpdated || recentAfter() != previousRecent) emit jobsChanged();
        if (stateUpdated) emit stateChanged();
        if (language() != previousLanguage) emit languageChanged();
        const QString error = m_state.value("error").toString();
        if (!error.isEmpty() && error != previousError) emit operationError(error);
    }
    if (m_state.value("busy").toBool()) {
        if (!m_timer.isActive()) m_timer.start();
    } else {
        m_timer.stop();
    }
}

bool Backend::systemDark() const
{
    if (m_portalScheme != 0) return m_portalScheme == 1;
    return qApp->styleHints()->colorScheme() == Qt::ColorScheme::Dark;
}

QString Backend::language() const
{
    const QString selected = m_state.value("settings").toMap().value("language", "system").toString();
    if (selected != "system") return selected;
    switch (QLocale::system().language()) {
    case QLocale::Russian: return "ru";
    case QLocale::Ukrainian: return "uk";
    default: return "en";
    }
}

QString Backend::systemAccent() const
{
    if (!m_portalAccent.isEmpty()) return m_portalAccent;
    const QColor accent = qApp->palette().color(QPalette::Accent);
    return accent.isValid() ? accent.name() : "#6159A6";
}

void Backend::appearanceChanged(const QString &nameSpace, const QString &key, const QDBusVariant &value)
{
    if (nameSpace != "org.freedesktop.appearance") return;
    if (key == "color-scheme") m_portalScheme = value.variant().toInt();
    if (key == "accent-color") {
        const auto argument = value.variant().value<QDBusArgument>();
        if (argument.currentType() == QDBusArgument::StructureType) {
            double red = 0, green = 0, blue = 0;
            argument.beginStructure();
            argument >> red >> green >> blue;
            argument.endStructure();
            if (red >= 0 && red <= 1 && green >= 0 && green <= 1 && blue >= 0 && blue <= 1)
                m_portalAccent = QColor::fromRgbF(red, green, blue).name();
        }
    }
    updateColors();
}

void Backend::updateColors()
{
    const auto settings = m_state.value("settings").toMap();
    const QString theme = settings.value("theme", "system").toString();
    QString accent = settings.value("accent", "system").toString();
    if (accent == "system") accent = systemAccent();
    auto response = call({{"op", "palette"}, {"color", accent},
        {"dark", theme == "dark" || (theme == "system" && systemDark())}});
    m_colors = response.value("value").toMap();
    emit colorsChanged();
}

void Backend::pasteLink()
{
    emit pasted(qApp->clipboard()->text().trimmed());
}

void Backend::copyLink(const QString &text)
{
    qApp->clipboard()->setText(text);
}

void Backend::openPath(const QString &path)
{
    if (path.startsWith("https://") || path.startsWith("http://"))
        QDesktopServices::openUrl(QUrl(path));
    else
        QDesktopServices::openUrl(QUrl::fromLocalFile(path));
}

void Backend::showFile(const QString &path)
{
    const auto url = QUrl::fromLocalFile(path);
    QDBusMessage message = QDBusMessage::createMethodCall("org.freedesktop.FileManager1",
        "/org/freedesktop/FileManager1", "org.freedesktop.FileManager1", "ShowItems");
    message << QStringList{url.toString()} << QString();
    auto *watcher = new QDBusPendingCallWatcher(QDBusConnection::sessionBus().asyncCall(message, 1500), this);
    connect(watcher, &QDBusPendingCallWatcher::finished, this, [this, path](QDBusPendingCallWatcher *finished) {
        if (finished->isError()) openPath(QFileInfo(path).absolutePath());
        finished->deleteLater();
    });
}

void Backend::trashFile(qint64 id, const QString &path)
{
    const auto record = job(id);
    if (record.value("status") != "completed") return;
    for (const auto &file : record.value("files").toList()) {
        if (file.toMap().value("path").toString() != path) continue;
        if (QFileInfo::exists(path) && !QFile::moveToTrash(path)) {
            emit operationError(tr("Не удалось переместить файл в корзину"));
            return;
        }
        invoke({{"op", "forget_file"}, {"id", id}, {"path", path}});
        return;
    }
}

void Backend::chooseWallpaper(const QUrl &url)
{
    QImage image(url.toLocalFile());
    if (image.isNull()) {
        emit operationError(tr("Не удалось открыть изображение"));
        return;
    }
    image = image.scaled(128, 128, Qt::KeepAspectRatio, Qt::SmoothTransformation).convertToFormat(QImage::Format_RGB32);
    QVariantList pixels;
    pixels.reserve(image.width() * image.height());
    for (int y = 0; y < image.height(); ++y)
        for (int x = 0; x < image.width(); ++x)
            pixels.append(static_cast<quint32>(image.pixel(x, y)));
    const auto response = call({{"op", "wallpaper_color"}, {"pixels", pixels}});
    if (response.value("ok").toBool()) {
        invoke({{"op", "settings"}, {"values", QVariantMap{{"accent", response.value("value").toMap().value("color")}}}});
    } else {
        emit operationError(response.value("error").toString());
    }
}

QString Backend::localPath(const QUrl &url) const { return url.toLocalFile(); }

QString Backend::bytes(double value) const
{
    const QStringList units{"B", "KB", "MB", "GB", "TB"};
    qsizetype unit = 0;
    while (value >= 1024 && unit < units.size() - 1) { value /= 1024; ++unit; }
    return QString::number(value, 'f', unit == 0 ? 0 : 1) + " " + units[unit];
}

QString Backend::duration(double seconds) const
{
    const int value = qMax(0, static_cast<int>(seconds));
    return value >= 3600 ? QString("%1:%2:%3").arg(value / 3600).arg(value / 60 % 60, 2, 10, QChar('0')).arg(value % 60, 2, 10, QChar('0'))
        : QString("%1:%2").arg(value / 60).arg(value % 60, 2, 10, QChar('0'));
}
