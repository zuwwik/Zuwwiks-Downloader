#pragma once

#include <QAbstractListModel>
#include <QVariantMap>
#include <QtQml/qqmlregistration.h>

class JobListModel : public QAbstractListModel
{
    Q_OBJECT
    QML_ELEMENT

public:
    using QAbstractListModel::QAbstractListModel;

    enum Section { Recent, Downloads, History };
    Q_ENUM(Section)

    int rowCount(const QModelIndex &parent = {}) const override;
    QVariant data(const QModelIndex &index, int role) const override;
    QHash<int, QByteArray> roleNames() const override;
    Q_INVOKABLE void reload(QObject *source, Section section, const QString &query);

private:
    void sync(const QList<QVariantMap> &wanted);
    QList<QVariantMap> m_rows;
};
