#pragma once

#include <QObject>
#include <QPointer>
#include <QWindow>
#include <memory>

// Only the workbench owns a tray icon. Stream workers never construct this type.
class WorkbenchTray : public QObject {
    Q_OBJECT
    Q_PROPERTY(bool sessionAvailable MEMBER sessionAvailable)
    Q_PROPERTY(bool online MEMBER online WRITE setOnline)
    Q_PROPERTY(bool serviceUnavailable MEMBER serviceUnavailable WRITE setServiceUnavailable)
    Q_PROPERTY(bool startsAtSignIn READ startsAtSignIn NOTIFY signInChanged)
    Q_PROPERTY(bool signInAvailable READ signInAvailable NOTIFY signInChanged)
    Q_PROPERTY(QString signInMessage READ signInMessage NOTIFY signInChanged)
public:
    explicit WorkbenchTray(QObject* parent = nullptr);
    ~WorkbenchTray() override;

    Q_INVOKABLE void attach(QWindow* window);
    Q_INVOKABLE bool hideToTray();
    Q_INVOKABLE void refreshSignIn();
    Q_INVOKABLE void setStartAtSignIn(bool enabled);
    Q_INVOKABLE void finishInitialLogin(bool signedIn);
    bool startsAtSignIn() const { return registered; }
    bool signInAvailable() const { return canRegister; }
    QString signInMessage() const { return logonNote; }
    void setOnline(bool value);
    void setServiceUnavailable(bool value);

signals:
    void signInChanged();
    void showSession();
    void resumed();
    void retryRequested();
    void exitRequested();

private:
    struct Native;
    std::unique_ptr<Native> native;
    QPointer<QWindow> mainWindow;
    bool online = false;
    bool serviceUnavailable = false;
    bool sessionAvailable = false;
    bool exiting = false;
    bool maximized = false;
    bool registered = false, canRegister = false, initialLoginChecked = false;
    QString logonNote;
    void signInSettings(int desired);
    void restore();
    void requestExit();
};
