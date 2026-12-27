#include "joblistmodel.h"
#include "backend.h"

#include <QSet>

namespace {
constexpr int RecordRole = Qt::UserRole + 1;

qint64 jobId(const QVariantMap &job)
{
    return job.value("id").toLongLong();
}
}

int JobListModel::rowCount(const QModelIndex &parent) const
{
    return parent.isValid() ? 0 : int(m_rows.size());
}

QVariant JobListModel::data(const QModelIndex &index, int role) const
{
    if (role != RecordRole || !index.isValid() || index.row() >= m_rows.size())
        return {};
    return m_rows.at(index.row());
}

QHash<int, QByteArray> JobListModel::roleNames() const
{
    return {{RecordRole, "record"}};
}

void JobListModel::reload(QObject *source, Section section, const QString &query)
{
    const auto *backend = qobject_cast<Backend *>(source);
    if (!backend) return;

    QList<QVariantMap> wanted;
    const auto recentAfter = backend->recentAfter();
    for (const auto &item : backend->jobs()) {
        const auto job = item.toMap();
        if (section == Recent) {
            if (jobId(job) <= recentAfter) break;
            wanted.append(job);
            if (wanted.size() == 8) break;
            continue;
        }

        const QString status = job.value("status").toString();
        const bool finished = status == "completed" || status == "cancelled";
        if (section == Downloads && !finished) {
            wanted.append(job);
        } else if (section == History && (finished || status == "failed") &&
                   job.value("media").toMap().value("title").toString().contains(query, Qt::CaseInsensitive)) {
            wanted.append(job);
        }
    }
    sync(wanted);
}

void JobListModel::sync(const QList<QVariantMap> &wanted)
{
    QSet<qint64> ids;
    ids.reserve(wanted.size());
    for (const auto &job : wanted) ids.insert(jobId(job));
    for (int row = rowCount() - 1; row >= 0; --row) {
        if (ids.contains(jobId(m_rows.at(row)))) continue;
        beginRemoveRows({}, row, row);
        m_rows.removeAt(row);
        endRemoveRows();
    }

    for (int row = 0; row < wanted.size(); ++row) {
        const auto &job = wanted.at(row);
        const auto id = jobId(job);
        int previous = row;
        while (previous < m_rows.size() && jobId(m_rows.at(previous)) != id) ++previous;
        if (previous == m_rows.size()) {
            beginInsertRows({}, row, row);
            m_rows.insert(row, job);
            endInsertRows();
            continue;
        }
        if (previous != row) {
            beginMoveRows({}, previous, previous, {}, row);
            m_rows.move(previous, row);
            endMoveRows();
        }
        if (m_rows.at(row).value("version") != job.value("version")) {
            m_rows[row] = job;
            emit dataChanged(index(row), index(row), {RecordRole});
        }
    }
}
