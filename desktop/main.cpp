#include "backend.h"
#include <QGuiApplication>
#include <QQmlApplicationEngine>
#include <QIcon>
#include <QFontDatabase>
#include <QFile>
#include <QJsonDocument>
#include <QTranslator>

class CatalogTranslator final : public QTranslator {
public:
    void setLanguage(const QString &language)
    {
        QFile file(":/qt/qml/Zuwwiks/locales/" + language + ".json");
        texts = file.open(QIODevice::ReadOnly) ? QJsonDocument::fromJson(file.readAll()).toVariant().toMap() : QVariantMap{};
    }
    bool isEmpty() const override { return texts.isEmpty(); }
    QString translate(const char *, const char *source, const char *, int) const override
    {
        return texts.value(QString::fromUtf8(source)).toString();
    }
private:
    QVariantMap texts;
};

int main(int argc, char *argv[])
{
    if (qEnvironmentVariableIsEmpty("QT_QPA_PLATFORM") && !qEnvironmentVariableIsEmpty("WAYLAND_DISPLAY"))
        qputenv("QT_QPA_PLATFORM", "wayland");
    QGuiApplication application(argc, argv);
    application.setApplicationName("Zuwwiks Downloader");
    application.setApplicationVersion(QStringLiteral(ZUWWIKS_VERSION));
    application.setOrganizationName("Zuwwiks");
    application.setDesktopFileName("com.zuwwiks.downloader");
    application.setWindowIcon(QIcon(":/qt/qml/Zuwwiks/assets/icon.svg"));
    QFontDatabase::addApplicationFont(":/qt/qml/Zuwwiks/assets/material-symbols-rounded.ttf");
    Backend backend;
    QQmlApplicationEngine engine;
    CatalogTranslator translator;
    const auto translate = [&] {
        application.removeTranslator(&translator);
        translator.setLanguage(backend.language());
        application.installTranslator(&translator);
        engine.retranslate();
    };
    QObject::connect(&backend, &Backend::languageChanged, &engine, translate);
    translate();
    engine.setInitialProperties({{"backend", QVariant::fromValue(&backend)}});
    engine.loadFromModule("Zuwwiks", "Main");
    if (engine.rootObjects().isEmpty()) return 1;
    return application.exec();
}
